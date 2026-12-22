import type { BusinessLineSpec, ReviewQuestionSpec } from '../types'

export const WORKBENCH_META = {
  instanceId: 'message-send',
  featureName: '发送消息（NotifyHub 全链路触达）',
  versionNote: '基于 NotifyHub V5 日志总线攒批架构（支持对照 V4 同步直写模式）',
  scopeNote:
    '覆盖单条发信责任链、大流量群发分片与秒级撤回、三路 MQ 物理隔离与抢占锁、Resilience4j 熔断切流、异步回执与 V5 攒批单向状态机、本地扫尾与主动查单对账闭环。',
}

export const BUSINESS_LINES: BusinessLineSpec[] = [
  // =========================================================================
  // Line 1: 单条消息发送主线
  // =========================================================================
  {
    id: 'single-send',
    name: '单条消息发送主线',
    shortName: '单条发信',
    summary:
      '业务方或运营台发起单条发送，经 6 关入口责任链前置风控与防重，按渠道/优先级投入物理隔离 Topic，异步消费外发并收敛至终态。',
    entrypoints: [
      'POST /api/v1/messages/send（上游业务直连）',
      'POST /api/v1/admin/messages/send（管理台发信调试，受 JWT 鉴权）',
    ],
    triggers: '同步 HTTP JSON 请求（含 bizId、templateCode、receiver、params、可选 ttlSeconds）',
    persistencePoint:
      'V5 模式：入口零写 MySQL，先同步投递业务 Topic，再异步投递 10 事件至 MSG_LOG_TOPIC 攒批落 msg_record；V4 模式：RocketMQ 事务消息半消息 + 本地事务同步 INSERT status=10。',
    completionCriteria:
      '同步接口在投递 MQ 成功后立即返回 {messageId, status: 10}；端到端以 SMS 异步回执/对账或 EMAIL 同步送达推进至不可逆终态 30（已送达）或 40（终态失败）。',
    feedbackTarget:
      '同步响应返回受理 messageId 或 4001~4010/5000 错误码；异步终态供 GET /api/v1/messages/{messageId} 与管理台查询。',
    sharedObjects: [
      'Redis: notify:idem:{bizId}',
      'Redis: notify:blacklist:{channelType}',
      'Redis: notify:dispatch:claim:{messageId}',
      'MySQL: msg_record / msg_template',
      'RocketMQ: MSG_SMS_HIGH / MSG_SMS_LOW / MSG_EMAIL / MSG_LOG',
    ],
    canvasWidth: 1120,
    canvasHeight: 560,
    defaultNodeId: 'ss-mq-dispatch',
    nodes: [
      {
        id: 'ss-entry',
        lineId: 'single-send',
        stepBadge: '入口',
        label: '接收单条发信请求',
        subtitle: 'MessageController / AdminMessageController',
        kind: 'entry',
        owner: 'controller',
        x: 24,
        y: 64,
        width: 170,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '接收业务方或管理端发信 JSON 请求，执行 Bean Validation 后创建 SendContext 交由 6 关责任链串行处理。',
          inputs: ['bizId（防重键）', 'templateCode', 'receiver', 'params', 'ttlSeconds（可选）'],
          outputs: ['SendContext -> 成功返回 {messageId, status: 10}；拦截返回 code=4001~4010'],
          stateChange: '无状态写入；若后续责任链抛 BizException 由 GlobalExceptionHandler 统一转为业务错误码响应。',
          failureBehavior: '入口校验失败不生成 messageId，不写 MySQL，不发 MQ。',
          rules: [
            {
              condition: 'POST /api/v1/messages/send',
              action: '业务公开域直接调用 MessageService.sendMessage',
              nextOutcome: '进入第 1 关 ParamCheckHandler',
              codeOrStatus: '无管理台 JWT 拦截',
            },
            {
              condition: 'POST /api/v1/admin/messages/send',
              action: '经 AdminAuthInterceptor JWT 验签后复用同一 MessageService',
              nextOutcome: '进入第 1 关 ParamCheckHandler',
              codeOrStatus: '未登录返回 401',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/controller/MessageController.java',
            lines: '29-33',
            symbol: 'MessageController.sendMessage',
            note: '业务方公开单条发送入口',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/controller/MessageControllerTest.java',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/admin/controller/AdminMessageController.java',
            lines: '42-45',
            symbol: 'AdminMessageController.sendMessage',
            note: '管理端发信调试代理入口',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/SendChainConfig.java',
            lines: '19-31',
            symbol: 'SendChainConfig.sendChainRoot',
            note: '装配 6 关固定顺序责任链',
          },
        ],
      },
      {
        id: 'ss-gate1-2',
        lineId: 'single-send',
        stepBadge: '01-02',
        label: '参数校验与 SETNX 防重',
        subtitle: 'ParamCheck → Idempotency',
        kind: 'gate',
        owner: 'chain.handler',
        x: 226,
        y: 64,
        width: 195,
        sideEffects: ['读/写 Redis'],
        mechanism: {
          responsibility:
            '第 1 关校验 bizId/templateCode/receiver 非空并 trim；第 2 关以 Redis SETNX notify:idem:{bizId} (TTL 24h) 在查库与风控前拦截并发重复提交。',
          inputs: ['SendContext.req', 'Redis notify:idem:{bizId}'],
          outputs: ['占位成功继续向下；命中重复直接拒绝 4005'],
          stateChange:
            '写入 Redis SETNX 24h 锁。关键回滚语义：下游第 3~6 关若抛出非 4005 异常，自动 DEL 释放防重键，允许上游修参后用原 bizId 重试。',
          failureBehavior:
            'Redis 故障时打 [ALERT] 日志并降级放行，由 MySQL uk_biz_id 兜底；若下游撞 uk_biz_id（4005）则保留 Redis 键挡住后续重放。',
          rules: [
            {
              condition: 'bizId / templateCode / receiver 为空',
              action: '第 1 关立即拒绝',
              nextOutcome: '阻断，零持久化',
              codeOrStatus: '4001 BAD_REQUEST',
            },
            {
              condition: 'Redis SETNX 返回 false',
              action: '第 2 关打印「命中 Redis SETNX 防重拦截」并拒绝',
              nextOutcome: '阻断，不释放原键',
              codeOrStatus: '4005 DUPLICATE_BIZ_ID',
            },
            {
              condition: '下游第 3~6 关抛非 4005 异常',
              action: 'finally/catch 静默删除 notify:idem:{bizId}',
              nextOutcome: '释放防重键，允许同 bizId 修正重试',
              codeOrStatus: '透传下游错误码',
            },
            {
              condition: 'Redis 连接/超时异常',
              action: '打 [ALERT] 降级放行',
              nextOutcome: '依赖 MySQL uk_biz_id 兜底（注意 V5 异步落库窗口）',
              codeOrStatus: '降级放行',
            },
          ],
          specVsImplNote: {
            spec: '重复 bizId 拒绝且不穿透数据库；前置风控拦截不得永久锁死 bizId。',
            impl: 'IdempotencyHandler 仅在非 4005 异常时 releaseQuietly；Redis 异常降级后，V5 模式下 uk_biz_id 校验延迟到 LogArchiveService 攒批落库时触发。',
          },
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/ParamCheckHandler.java',
            lines: '17-41',
            symbol: 'ParamCheckHandler.doHandle',
            note: '第 1 关基础参数必填与去空白校验',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/IdempotencyHandler.java',
            lines: '42-85',
            symbol: 'IdempotencyHandler.doHandle',
            note: '第 2 关 Redis SETNX 防重、异常释放与降级逻辑',
            configKeys: ['notify.idempotency.ttl-hours (24)'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/controller/IdempotencyReplayIntegrationTest.java',
          },
        ],
      },
      {
        id: 'ss-gate3-4',
        lineId: 'single-send',
        stepBadge: '03-04',
        label: '模板缓存渲染与 DFA/计费',
        subtitle: 'TemplateRender → Sensitive&Billing',
        kind: 'gate',
        owner: 'chain.handler / risk',
        x: 456,
        y: 64,
        width: 210,
        sideEffects: ['读/写 Caffeine', '读/写 Redis'],
        sharedWithLines: ['batch-send-cancel'],
        mechanism: {
          responsibility:
            '第 3 关经 Caffeine L1 → Redis L2（空值防穿透 + 随机 TTL）→ MySQL L3 获取模板，校验启用状态、渠道与接收人格式并渲染 ${key}；第 4 关执行 DFA 敏感词扫描及 SMS 70/67 字分段计费上限校验。',
          inputs: ['templateCode', 'receiver', 'params', 'sensitive-words.txt（10 词）'],
          outputs: ['SendContext.template', 'SendContext.renderedContent', 'SendContext.smsSegments'],
          stateChange: '仅可能回填 Caffeine/Redis 模板缓存；任一拦截都会回溯第 2 关释放 bizId 防重键且零落库。',
          failureBehavior: '模板不存在(4002)、停用(4003)、格式错(4001)、缺变量(4004)、敏感词(4007)、超计费段数(4010) 全部前置拒绝。',
          rules: [
            {
              condition: '模板不存在或 status != 1',
              action: '拒绝并缓存空值/状态',
              nextOutcome: '阻断并释放 bizId',
              codeOrStatus: '4002 / 4003',
            },
            {
              condition: '手机号/邮箱格式不合渠道规则或残留 ${key}',
              action: 'ReceiverFormatValidator / TemplateRenderer 拦截',
              nextOutcome: '阻断并释放 bizId',
              codeOrStatus: '4001 / 4004',
            },
            {
              condition: 'DFA 前缀树命中敏感词',
              action: 'SensitiveWordFilter.firstHit 返回首个命中词',
              nextOutcome: '阻断并释放 bizId',
              codeOrStatus: '4007',
            },
            {
              condition: 'SMS 长度 <=70 计 1 条，>70 按 ceil(len/67) > maxSegments(3)',
              action: 'SmsBillingCalculator 阻断超长资损短信（EMAIL 跳过计费）',
              nextOutcome: '阻断并释放 bizId',
              codeOrStatus: '4010',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/TemplateRenderHandler.java',
            lines: '26-48',
            symbol: 'TemplateRenderHandler.doHandle',
            note: '第 3 关多级缓存读取、格式校验与占位符渲染',
            configKeys: [
              'notify.template-cache.local-ttl-seconds (300)',
              'notify.template-cache.redis-base-ttl-seconds (1800)',
            ],
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/SensitiveWordAndBillingHandler.java',
            lines: '23-43',
            symbol: 'SensitiveWordAndBillingHandler.doHandle',
            note: '第 4 关 DFA 敏感词与 70/67 短信计费上限检查',
            configKeys: ['notify.sms.max-segments (3)', 'notify.sensitive.words-location'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/risk/SensitiveWordFilterTest.java',
          },
        ],
      },
      {
        id: 'ss-gate5',
        lineId: 'single-send',
        stepBadge: '05',
        label: '渠道黑名单判定',
        subtitle: 'BlacklistHandler（高优默认跳过）',
        kind: 'decision',
        owner: 'chain.handler / risk',
        x: 700,
        y: 64,
        width: 185,
        sideEffects: ['读/写 Redis'],
        sharedWithLines: ['batch-send-cancel'],
        mechanism: {
          responsibility:
            '检查接收人是否在 Redis Set notify:blacklist:{channelType} 中。高优消息（priority=1，如登录验证码）默认按配置跳过黑名单，保障关键验证触达。',
          inputs: ['channelType', 'priority', 'receiver', 'notify.blacklist.skip-high-priority'],
          outputs: ['放行进入第 6 关 或 抛 4006 拒绝'],
          stateChange: '只读 Redis SISMEMBER；命中拦截不写 msg_record，并由第 2 关释放 bizId。',
          failureBehavior: '低优命中黑名单直接抛 4006，记录 INFO 日志「命中渠道黑名单拦截」。',
          rules: [
            {
              condition: 'skip-high-priority=true 且 priority == 1',
              action: '直接跳过 Redis 黑名单查询并放行',
              nextOutcome: '进入第 6 关 MQ 投递（如验证码）',
              codeOrStatus: '放行',
            },
            {
              condition: 'priority == 2（或关闭跳过）且 SISMEMBER=true',
              action: '记录拦截日志并抛出 BLACKLIST_INTERCEPTED',
              nextOutcome: '阻断、释放 bizId、零落库',
              codeOrStatus: '4006',
            },
            {
              condition: 'SISMEMBER=false',
              action: '放行',
              nextOutcome: '进入第 6 关 MQ 投递',
              codeOrStatus: '放行',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/BlacklistHandler.java',
            lines: '35-52',
            symbol: 'BlacklistHandler.doHandle',
            note: '第 5 关渠道黑名单检查与高优跳过策略',
            configKeys: ['notify.blacklist.skip-high-priority (true)'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/BlacklistServiceTest.java',
          },
        ],
      },
      {
        id: 'ss-intercept-end',
        lineId: 'single-send',
        stepBadge: '拦截终态',
        label: '前置拒绝（零落库）',
        subtitle: '4001~4010 响应上游，不写 msg_record',
        kind: 'terminal',
        owner: 'GlobalExceptionHandler',
        x: 456,
        y: 236,
        width: 210,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '统一承接第 1~5 关所有拦截型失败，向调用方返回明确业务错误码，不占用 msg_record 与 uk_biz_id。',
          inputs: ['BizException(4001~4010)'],
          outputs: ['HTTP 200 JSON {code: 400x, message}'],
          stateChange: '除 4005 保留防重键外，其余拦截均已释放 Redis 防重键；msg_record 查不到记录。',
          failureBehavior: '属于预期风控拒单，无重试与补投。',
          rules: [
            {
              condition: 'code == 4005',
              action: '保留 Redis 24h 防重键，拒绝重放',
              nextOutcome: '上游应按原单查询，不产生新流水',
              codeOrStatus: '4005',
            },
            {
              condition: 'code ∈ {4001,4002,4003,4004,4006,4007,4010}',
              action: '已释放 bizId 防重键且零写库',
              nextOutcome: '修正参数或解封后可用原 bizId 重试',
              codeOrStatus: '4001~4010',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/common/ErrorCode.java',
            lines: '13-33',
            symbol: 'ErrorCode',
            note: '全量前置校验与风控拦截错误码定义',
          },
        ],
      },
      {
        id: 'ss-mq-dispatch',
        lineId: 'single-send',
        stepBadge: '06',
        label: 'MQ 分级投递 + 10 受理事件',
        subtitle: 'MqDispatchHandler（V5 零写库）',
        kind: 'async_boundary',
        owner: 'chain.handler / mq',
        x: 916,
        y: 64,
        width: 180,
        sideEffects: ['投递 RocketMQ'],
        sharedWithLines: ['callback-logbus'],
        mechanism: {
          responsibility:
            '生成全局唯一 MSG_UUID，按「请求 TTL > 模板 TTL > 渠道默认 TTL」计算 expireAtMillis，路由至物理隔离 Topic，并返回 {messageId, status: 10}。',
          inputs: ['SendContext（含已渲染文案、模板、优先级）', 'notify.log-bus.enabled'],
          outputs: ['业务 Topic 消息 + MSG_LOG_TOPIC (status=10 CREATE 事件) + 同步响应 10'],
          stateChange:
            'V5 模式（默认）：先 syncSend 业务 Topic，成功后再投递 10 事件至 MSG_LOG_TOPIC（失败重试 1 次，仍失败仅打 [ALERT] 不抛异常，防止释放 bizId 造成重复发短信）。V4 模式：事务半消息同步 INSERT status=10。',
          failureBehavior:
            '若第 1 步业务 Topic syncSend 失败，直接抛 5000，触发第 2 关释放 bizId，不在日志总线留脏 10。',
          rules: [
            {
              condition: 'SMS + priority=1',
              action: '投递 MSG_SMS_HIGH_TOPIC（默认 TTL 60s）',
              nextOutcome: '高优消费者 8~32 线程极速消费（1s 重投）',
              codeOrStatus: 'status=10 受理返回',
            },
            {
              condition: 'SMS + priority=2',
              action: '投递 MSG_SMS_LOW_TOPIC（默认 TTL 7200s）',
              nextOutcome: '低优消费者 4~16 线程消费',
              codeOrStatus: 'status=10 受理返回',
            },
            {
              condition: 'EMAIL',
              action: '投递 MSG_EMAIL_TOPIC（默认 TTL 7200s）',
              nextOutcome: '邮件消费者 2~8 线程消费',
              codeOrStatus: 'status=10 受理返回',
            },
            {
              condition: 'V5 中业务 MQ 成功但 10 日志事件两次投递均失败',
              action: '打 [ALERT] 日志但不抛异常，保留 bizId 防重',
              nextOutcome: '可能出现下游 20/30 先于 10 到达且缺初始行',
              codeOrStatus: '[ALERT] 证据缺口点',
            },
          ],
          specVsImplNote: {
            spec: '入口零同步写 MySQL 削峰，且不能因日志投递失败导致上游重试双发。',
            impl: '先发业务 Topic、后发 10 日志事件，保证发业务失败可干净回滚，同时防止日志抖动触发双发。',
            divergenceWarning:
              '消费者可能在 10 事件尚未落库前就已收到消息并外发（依赖 Redis 抢占锁与 LogArchiveService 乱序重投兜底）。',
          },
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/chain/handler/MqDispatchHandler.java',
            lines: '68-156',
            symbol: 'MqDispatchHandler.doHandle / dispatchViaLogBus',
            note: '生成 messageId、计算 TTL、先发业务 MQ 后发 10 事件',
            configKeys: [
              'notify.log-bus.enabled (true)',
              'notify.log-bus.send-timeout-ms (3000)',
              'notify.status.high-priority-default-ttl-seconds (60)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/controller/MessageSendLogBusIntegrationTest.java',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/MqTopics.java',
            lines: '39-46',
            symbol: 'MqTopics.resolveTopic',
            note: '渠道与优先级到物理隔离 Topic 映射',
          },
        ],
      },
      {
        id: 'ss-consumers',
        lineId: 'single-send',
        stepBadge: '异步消费',
        label: '三路隔离消费与外发抢占',
        subtitle: 'High/Low SMS & Email Consumer → Executor',
        kind: 'process',
        owner: 'mq / consumer',
        x: 840,
        y: 345,
        width: 256,
        sideEffects: ['读/写 Redis', '投递 RocketMQ'],
        sharedWithLines: ['failover-dispatch', 'batch-send-cancel'],
        mechanism: {
          responsibility:
            '独立消费组分别拉取高优短信、低优短信、邮件；先检 expireAtMillis 过期作废，再抢占发送权（V5 为 Redis SETNX notify:dispatch:claim:{messageId}，V4 为 DB 10→15 行锁），经 ChannelRouter 外发。',
          inputs: ['MessageDispatchTask', 'reconsumeTimes (0/1/2)'],
          outputs: ['SMS 进 SmsVendorGateway；EMAIL 进 EmailChannelSender 直接落 30'],
          stateChange:
            '未抢到锁判定重复投递直接 ACK 跳过；已过期落 40(4012)；可重试失败释放锁并抛异常由 RocketMQ 重投（最多 3 次，reconsumeTimes=0,1,2）；末次失败不释放锁直接落 40。',
          failureBehavior:
            '高优短信重投延迟固定 1s（delayLevelWhenNextConsume=1）；低优/邮件按 Broker 默认阶梯延迟。读超时 5003 禁止重投直接落 45。',
          rules: [
            {
              condition: 'now >= expireAtMillis',
              action: '抢占后直接上报 40 / 4012 作废，不调用供应商',
              nextOutcome: '终态 40（绝不补发）',
              codeOrStatus: '4012 MESSAGE_EXPIRED',
            },
            {
              condition: 'tryClaim 失败（已被消费）',
              action: '判定重复投递，安全跳过并 ACK',
              nextOutcome: '不重复发送',
              codeOrStatus: '跳过 ACK',
            },
            {
              condition: 'EMAIL 渠道发送成功',
              action: 'EmailChannelSender 返回 deliveredImmediately=true',
              nextOutcome: '直接发 30 事件至 MSG_LOG_TOPIC（不经 20 与回执）',
              codeOrStatus: 'status=30 (EMAIL_MOCK)',
            },
            {
              condition: 'SMS 渠道外发',
              action: '委托 SmsVendorGateway 主备容灾发送',
              nextOutcome: '成功发 20 事件，超时落 45，可重试异常触发重投',
              codeOrStatus: '转入熔断切流链路',
            },
          ],
          specVsImplNote: {
            spec: '同一 messageId 仅允许外发一次；验证码超期直接作废。',
            impl: 'V5 模式下不向 MySQL 写 status=15（仅靠 Redis 抢占锁），因此 msg_record 中看不到 15 状态。',
            divergenceWarning:
              '若外发供应商成功但进程在发 20 刷盘前停机，msg_record 会停在 10，表面像未外发（见 RQ-1）。',
          },
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/MessageDispatchExecutor.java',
            lines: '83-180',
            symbol: 'MessageDispatchExecutor.sendAndUpdate / tryClaim',
            note: '过期作废、Redis/DB 抢占锁与成功/失败状态回写',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/mq/MessageDispatchExecutorTest.java',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/ConsumerSendBridge.java',
            lines: '35-96',
            symbol: 'ConsumerSendBridge.dispatch / handleFailure',
            note: '统一重投、5003 落 45 与末次耗尽落 40 策略',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/channel/EmailChannelSender.java',
            lines: '24-31',
            symbol: 'EmailChannelSender.send',
            note: '邮件模拟外发并直接标记 deliveredImmediately=true',
          },
        ],
      },
      {
        id: 'ss-outcome',
        lineId: 'single-send',
        stepBadge: '终态收敛',
        label: '流水归档与终态反馈',
        subtitle: '30 已送达 / 40 终态失败 / 45 待对账',
        kind: 'terminal',
        owner: 'LogArchiveService / Reconciler',
        x: 150,
        y: 370,
        width: 260,
        sideEffects: ['写 MySQL'],
        sharedWithLines: ['callback-logbus', 'self-heal-reconcile'],
        mechanism: {
          responsibility:
            '经 MSG_LOG_TOPIC 攒批归档或主动对账收敛每条消息的最终状态，向查单接口与管理台提供可追溯流水。',
          inputs: ['10 / 20 / 30 / 40 / 45 状态事件', '异步回执 / 主动查单结果'],
          outputs: ['msg_record 终态记录'],
          stateChange: '单向推进至不可逆 30 或 40；若停留在 10/20/45，由后台扫尾与对账线程接管收敛。',
          failureBehavior: '重试耗尽的低优短信与邮件写入 next_retry_time（60/300/900s）；高优短信直接放弃。',
          rules: [
            {
              condition: 'status == 30',
              action: '终态锁定，清空 fail_reason / error_code / 调度时间',
              nextOutcome: '免疫任何迟到 20 或失败回执',
              codeOrStatus: '30 DELIVERED',
            },
            {
              condition: 'status == 40 且 errorCode ∈ {5000,5001,5002}（低优/邮件）',
              action: '写入阶梯 next_retry_time，等待 LocalStatusReaper 补投',
              nextOutcome: '最多自动补投 3 次',
              codeOrStatus: '40（可后台补投）',
            },
            {
              condition: 'status == 40 且 errorCode=4012 或 NULL（撤回）或高优',
              action: 'next_retry_time=NULL，终态终止',
              nextOutcome: '绝不补发',
              codeOrStatus: '40（永久终止）',
            },
            {
              condition: 'status == 45（5003 读超时）',
              action: '排入 next_query_time=NOW()+30s',
              nextOutcome: '等待回执或 DeliveryReconciler 主动查单',
              codeOrStatus: '45 UNKNOWN',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LogArchiveService.java',
            lines: '183-242',
            symbol: 'LogArchiveService.archiveBatch',
            note: '攒批归档与单向状态机落库总入口',
          },
        ],
      },
    ],
    edges: [
      { id: 'e-ss-1', lineId: 'single-send', from: 'ss-entry', to: 'ss-gate1-2', label: '校验防重', kind: 'main' },
      { id: 'e-ss-2', lineId: 'single-send', from: 'ss-gate1-2', to: 'ss-gate3-4', label: 'SETNX 通过', kind: 'main' },
      { id: 'e-ss-3', lineId: 'single-send', from: 'ss-gate3-4', to: 'ss-gate5', label: '风控通过', kind: 'main' },
      { id: 'e-ss-4', lineId: 'single-send', from: 'ss-gate5', to: 'ss-mq-dispatch', label: '放行/高优跳过', kind: 'main' },
      {
        id: 'e-ss-rej-1',
        lineId: 'single-send',
        from: 'ss-gate1-2',
        to: 'ss-intercept-end',
        label: '4001 / 4005',
        kind: 'reject',
        pathHint: 'elbow',
      },
      {
        id: 'e-ss-rej-2',
        lineId: 'single-send',
        from: 'ss-gate3-4',
        to: 'ss-intercept-end',
        label: '4002~4004 / 4007 / 4010',
        kind: 'reject',
      },
      {
        id: 'e-ss-rej-3',
        lineId: 'single-send',
        from: 'ss-gate5',
        to: 'ss-intercept-end',
        label: '4006 低优黑名单',
        kind: 'reject',
        pathHint: 'elbow',
      },
      {
        id: 'e-ss-async',
        lineId: 'single-send',
        from: 'ss-mq-dispatch',
        to: 'ss-consumers',
        label: '异步消费（高优/低优/邮件三路隔离）',
        kind: 'async',
      },
      {
        id: 'e-ss-retry-loop',
        lineId: 'single-send',
        from: 'ss-consumers',
        to: 'ss-consumers',
        label: 'MQ 重投循环（0→1→2，高优 1s）',
        kind: 'loop',
        pathHint: 'curve-bottom',
        loopMeta: {
          unit: '单条 MessageDispatchTask',
          stateDelta: 'reconsumeTimes 0→1→2；非末次可重试失败释放 Redis 抢占锁',
          continueCondition: '异常为确定未送达（5001/5002/系统异常）且 reconsumeTimes < 2',
          returnTarget: 'RocketMQ 重新投递至原消费组 onMessage',
          exitCondition: '外发成功 / 5003 落 45 / 过期 4012 / 达末次(reconsumeTimes==2)落 40 并 ACK',
          loopType: 'retry',
        },
      },
      {
        id: 'e-ss-done',
        lineId: 'single-send',
        from: 'ss-consumers',
        to: 'ss-outcome',
        label: '上报 20/30/40/45 → 归档/回执/对账收敛',
        kind: 'main',
      },
    ],
  },

  // =========================================================================
  // Line 2: 大流量群发与秒级撤回
  // =========================================================================
  {
    id: 'batch-send-cancel',
    name: '大流量群发与秒级撤回',
    shortName: '群发与撤回',
    summary:
      '上传百万级 CSV/TXT 人群包，流式落盘 + 逐行解析 + 每 500 条分片投递低优主题防 OOM；支持随时经 Redis + BROADCASTING 广播秒级止损撤回。',
    entrypoints: [
      'POST /api/v1/tasks/batch-send（上传 CSV/TXT 人群包，仅支持 SMS）',
      'POST /api/v1/tasks/{taskId}/cancel（秒级撤回任务，支持幂等重调）',
      '管理端代理 /api/v1/admin/tasks/batch-send & /{taskId}/cancel',
    ],
    triggers: '运营上传人群包文件，或在中途下发撤回指令；后台线程池 batch-task-* 与 LowPrioritySmsConsumer(TAG=BATCH) 异步执行。',
    persistencePoint:
      '入口即写 Redis 任务态与 MySQL msg_batch_task(RUNNING)；单条消息明细不在上传时建单，而在消费拆包时按条上报 10 或撤回 40 至 MSG_LOG_TOPIC。',
    completionCriteria:
      '阶段 1（投递完成）：msg_batch_task 状态收敛为 COMPLETED / CANCELLED / FAILED；阶段 2（送达收敛）：所有已分片消息在 msg_record 中收敛为 30 或 40。',
    feedbackTarget:
      '提交立即返回 {taskId, status: RUNNING}；撤回返回 {alreadyCancelled, broadcastSent}；管理台聚合 msg_batch_task + msg_record(LIKE taskId_%) 展示双阶段进度。',
    sharedObjects: [
      'MySQL: msg_batch_task / msg_record (biz_id=taskId_rowSeq)',
      'Redis: notify:task:cancel:{taskId} (TTL 24h)',
      'Caffeine: TaskCancelChecker 本地正/负缓存（负缓存 500ms）',
      'RocketMQ: MSG_SMS_LOW_TOPIC:BATCH & MSG_TASK_CANCEL_TOPIC (BROADCASTING)',
    ],
    canvasWidth: 1120,
    canvasHeight: 540,
    defaultNodeId: 'bs-consume-batch',
    nodes: [
      {
        id: 'bs-submit',
        lineId: 'batch-send-cancel',
        stepBadge: '入口',
        label: '上传暂存与任务建单',
        subtitle: 'BatchTaskService.submitBatchSend',
        kind: 'entry',
        owner: 'service.BatchTaskService',
        x: 24,
        y: 96,
        width: 195,
        sideEffects: ['读/写 Redis', '写 MySQL'],
        mechanism: {
          responsibility:
            '校验仅允许已启用的 SMS 模板；使用 InputStream.transferTo 流式转存临时文件（避免请求结束容器删除且不常驻堆内存），初始化 Redis 与 msg_batch_task(RUNNING)，提交异步线程池。',
          inputs: ['MultipartFile（最大 100MB，>1MB 落盘）', 'templateCode'],
          outputs: ['{taskId, templateCode, status: RUNNING}'],
          stateChange: '写临时文件 + Redis 任务态 + MySQL msg_batch_task(RUNNING)。队列满（max=4, queue=32）删临时文件并标 FAILED。',
          failureBehavior: '非 SMS 模板、空文件、停用模板立即拒绝；线程池拒绝执行抛出 5000。',
          rules: [
            {
              condition: '模板非 SMS 或未启用',
              action: '直接拒绝，不创建任务',
              nextOutcome: '返回 4001/4002/4003',
              codeOrStatus: '4001~4003',
            },
            {
              condition: '校验通过且线程池受理',
              action: '同步返回 taskId，后台线程异步流式读取',
              nextOutcome: '进入流式逐行解析循环',
              codeOrStatus: 'RUNNING',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/controller/BatchTaskController.java',
            lines: '27-33',
            symbol: 'BatchTaskController.submitBatchSend',
            note: '群发任务提交接口',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/BatchTaskService.java',
            lines: '143-189',
            symbol: 'BatchTaskService.submitBatchSend',
            note: '流式转存临时文件、初始化任务元数据与提交异步池',
            configKeys: [
              'spring.servlet.multipart.file-size-threshold (1MB)',
              'notify.batch.chunk-size (500)',
              'notify.batch.queue-capacity (32)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/BatchTaskServiceTest.java',
          },
        ],
      },
      {
        id: 'bs-stream-chunk',
        lineId: 'batch-send-cancel',
        stepBadge: '流式分片',
        label: '逐行过滤与 500 条分片入队',
        subtitle: 'processStagedFile（-Xmx128m 防 OOM）',
        kind: 'process',
        owner: 'service.BatchTaskService',
        x: 270,
        y: 96,
        width: 230,
        sideEffects: ['读/写 Redis', '投递 RocketMQ', '写 MySQL'],
        sharedWithLines: ['single-send'],
        mechanism: {
          responsibility:
            'BufferedReader 逐行解析，复用格式校验/模板渲染/DFA 敏感词/计费段数护栏；攒满 500 条批量查 Redis 黑名单，再按 500 条封装 BatchDispatchMessage 投递 MSG_SMS_LOW_TOPIC:BATCH。',
          inputs: ['stagedFile', 'template', 'chunkSize=500', 'cancelCheckInterval=100 行'],
          outputs: ['BatchDispatchMessage（每批 ≤500 条，bizId=taskId_rowSeq）', 'msg_batch_task 终态统计'],
          stateChange:
            '每 100 行及每批入队前检查撤回标记；一旦命中立即停止读取与投递并标 CANCELLED。无论成功/取消/异常，finally 必删临时文件。',
          failureBehavior: '单行非法/敏感词/超计费仅记 invalidCount 跳过；黑名单记 blacklistedCount 跳过；表头错误或 MQ 投递失败整任务落 FAILED。',
          rules: [
            {
              condition: '单行格式/变量/敏感词/计费超限',
              action: 'invalidCount++ 并跳过，不中断任务',
              nextOutcome: '不进入 candidateBuffer，零流水',
              codeOrStatus: 'invalidCount',
            },
            {
              condition: '批量黑名单检查命中（SMS 渠道）',
              action: 'blacklistedCount++ 并剔除（群发固定低优 P2，不跳过黑名单）',
              nextOutcome: '不入 MQ，零流水',
              codeOrStatus: 'blacklistedCount',
            },
            {
              condition: '每 100 行或分片投递前检测到 cancel=true',
              action: '中止循环，落库 CANCELLED 与当前进度',
              nextOutcome: '未读取行不再入队',
              codeOrStatus: 'CANCELLED',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/BatchTaskService.java',
            lines: '251-450',
            symbol: 'BatchTaskService.processStagedFile / dispatchBatch',
            note: '逐行流式解析、每 100 行撤回检查与 500 条分片投递',
            configKeys: ['notify.batch.chunk-size (500)', 'notify.batch.cancel-check-interval-lines (100)'],
          },
        ],
      },
      {
        id: 'bs-cancel-api',
        lineId: 'batch-send-cancel',
        stepBadge: '撤回入口',
        label: '写入撤回键 + 全集群广播',
        subtitle: 'cancelTask → MSG_TASK_CANCEL_TOPIC',
        kind: 'entry',
        owner: 'BatchTaskService / TaskCancelBroadcastConsumer',
        x: 270,
        y: 320,
        width: 230,
        sideEffects: ['读/写 Redis', '读/写 Caffeine', '广播刷新', '写 MySQL'],
        mechanism: {
          responsibility:
            '写入 Redis SET notify:task:cancel:{taskId} 1 EX 86400、立即刷新本节点 Caffeine 撤回集合、更新 msg_batch_task.status=CANCELLED，并向 BROADCASTING 主题发送 TaskCancelEvent。',
          inputs: ['taskId'],
          outputs: ['{alreadyCancelled, broadcastSent}', '全集群各节点 Caffeine 立即标为已撤回'],
          stateChange: 'Redis 撤回标记持久化 24h；各节点 TaskCancelBroadcastConsumer 收到广播秒级失效本地负缓存。',
          failureBehavior:
            '即使广播投递失败，消费端 Caffeine 负缓存仅 500ms（cancel-negative-cache-ttl-ms=500），最多 500ms 后必回源 Redis 兜底收敛。',
          rules: [
            {
              condition: '首次调用 cancelTask',
              action: '写 Redis + 刷本地 Caffeine + 改 DB + 发 BROADCASTING 广播',
              nextOutcome: '全集群约 ~200ms 内停发',
              codeOrStatus: 'alreadyCancelled=false',
            },
            {
              condition: '重复调用 cancelTask',
              action: '幂等刷新 Redis TTL 并重新发广播补发止损',
              nextOutcome: '安全无副作用',
              codeOrStatus: 'alreadyCancelled=true',
            },
            {
              condition: '广播发送异常',
              action: '打 [ALERT]，但接口仍返回 broadcastSent=false',
              nextOutcome: '靠 500ms 负缓存过期回源 Redis 兜底',
              codeOrStatus: '500ms 兜底窗口',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/BatchTaskService.java',
            lines: '198-246',
            symbol: 'BatchTaskService.cancelTask',
            note: '写 Redis 撤回键、落库 CANCELLED 与发送 BROADCASTING 广播',
            configKeys: ['notify.batch.cancel-negative-cache-ttl-ms (500)'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/mq/consumer/TaskCancelBroadcastConsumerTest.java',
          },
        ],
      },
      {
        id: 'bs-consume-batch',
        lineId: 'batch-send-cancel',
        stepBadge: '消费拆包',
        label: '消费前二次撤回校验与逐条外发',
        subtitle: 'LowPrioritySmsConsumer → BatchDispatchProcessor',
        kind: 'decision',
        owner: 'mq.BatchDispatchProcessor',
        x: 575,
        y: 185,
        width: 245,
        sideEffects: ['读/写 Caffeine', '读/写 Redis', '投递 RocketMQ'],
        sharedWithLines: ['single-send', 'failover-dispatch'],
        mechanism: {
          responsibility:
            '按 TAG=BATCH 接收 500 条分片。整批开始前和每条外发前均调用 taskCancelChecker.isCancelled(taskId)；未撤回则先上报 10 受理事件再复用 ConsumerSendBridge 逐条外发。',
          inputs: ['BatchDispatchMessage(≤500 条)', 'reconsumeTimes', 'TaskCancelChecker'],
          outputs: ['未撤回条 → 上报 10 并走外发；已撤回条 → 批量上报 40(群发任务已撤回)'],
          stateChange:
            '中途某条触发可重试异常会抛出导致整批重投，但已外发条因持有 Redis 抢占锁（isClaimed=true）重投时自动跳过且撤回时不覆盖已发记录。',
          failureBehavior: '命中撤回时直接批量上报 status=40（errorCode=NULL, failReason=群发任务已撤回）并 ACK，绝不再进入 40 自动重试。',
          rules: [
            {
              condition: '整批开始前 isCancelled(taskId) == true',
              action: '跳过整批外发，对未抢占条目批量发 40 撤回事件',
              nextOutcome: '整批秒级拦截并 ACK',
              codeOrStatus: '40 (errorCode=NULL)',
            },
            {
              condition: '循环至第 i 条时检测到撤回',
              action: '前 i 条已发出不回滚，剩余 items[i..n] 批量落 40 撤回',
              nextOutcome: '精确守恒：已发 + 撤回拦截 == 分片总数',
              codeOrStatus: '中途止损 ACK',
            },
            {
              condition: '未撤回且为重投批次中已抢占条',
              action: '跳过重复发 10，ConsumerSendBridge tryClaim 返回 false 跳过',
              nextOutcome: '整批重投不导致已发条重复发送',
              codeOrStatus: '幂等跳过',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/BatchDispatchProcessor.java',
            lines: '59-179',
            symbol: 'BatchDispatchProcessor.process / recordCancelledItems',
            note: '整批/逐条二次撤回检查、10 上报与撤回 40 归档',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/mq/BatchDispatchProcessorTest.java',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/consumer/LowPrioritySmsConsumer.java',
            lines: '48-65',
            symbol: 'LowPrioritySmsConsumer.onMessage',
            note: '依据 TAG_BATCH 分流群发分片与单条低优短信',
          },
        ],
      },
      {
        id: 'bs-dispatched',
        lineId: 'batch-send-cancel',
        stepBadge: '正常外发',
        label: '复用单条容灾外发链路',
        subtitle: 'ConsumerSendBridge → SmsVendorGateway',
        kind: 'terminal',
        owner: 'mq / client',
        x: 880,
        y: 80,
        width: 210,
        sideEffects: ['外部 HTTP 调用', '投递 RocketMQ'],
        sharedWithLines: ['failover-dispatch', 'callback-logbus'],
        mechanism: {
          responsibility:
            '每条拆包后的消息构造 MessageDispatchTask，与单条短信共享完全一致的过期检查、Redis 抢占锁、VENDOR_A/B 熔断切流及日志总线归档。',
          inputs: ['MessageDispatchTask（priority=2）'],
          outputs: ['20 / 30 / 40 / 45 流水记录（bizId = taskId_rowSeq）'],
          stateChange: '可被后续异步回执、LocalStatusReaper、DeliveryReconciler 独立收敛。',
          failureBehavior: '若任务稍后被撤回，CompensationPolicy 护栏第 3 步也会拦截历史 10/40/45 的自动补投。',
          rules: [
            {
              condition: '正常发出且收到回执',
              action: '收敛至 30 已送达',
              nextOutcome: '计入 deliveredCount',
              codeOrStatus: '30 DELIVERED',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/BatchDispatchProcessor.java',
            lines: '91-103',
            symbol: 'BatchDispatchProcessor.process (singleTask dispatch)',
            note: '拆包后复用 ConsumerSendBridge.dispatch',
          },
        ],
      },
      {
        id: 'bs-cancelled-end',
        lineId: 'batch-send-cancel',
        stepBadge: '撤回终态',
        label: '落 40 撤回拦截流水（防重投）',
        subtitle: 'status=40, errorCode=NULL, 群发任务已撤回',
        kind: 'terminal',
        owner: 'LogArchiveService',
        x: 880,
        y: 320,
        width: 210,
        sideEffects: ['写 MySQL'],
        sharedWithLines: ['callback-logbus'],
        mechanism: {
          responsibility:
            '批量上报 batchCancelled 事件至 MSG_LOG_TOPIC，落库为 status=40、error_code=NULL、next_retry_time=NULL，与已发送条数构成可核对的精确守恒账目。',
          inputs: ['MsgLogEvent.batchCancelled'],
          outputs: ['msg_record (status=40, fail_reason=群发任务已撤回)'],
          stateChange: '终态锁定，既不会覆盖已送达 30，也不会被 LocalStatusReaper 误捞起补投。',
          failureBehavior: '无重投。注意：历史早于 ADR-0003 的撤回压测数据在 msg_batch_task 表中可能无主任务记录（见 RQ-7）。',
          rules: [
            {
              condition: 'errorCode == NULL 且 failReason == 群发任务已撤回',
              action: '终态归档，永久排除自动重投',
              nextOutcome: '计入 cancelledFailedCount',
              codeOrStatus: '40 (NULL)',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/BatchDispatchProcessor.java',
            lines: '129-174',
            symbol: 'BatchDispatchProcessor.recordCancelledItems',
            note: 'V5 批量发撤回 40 事件；V4 batchInsertIgnore + 仅推进 status=10',
          },
        ],
      },
    ],
    edges: [
      { id: 'e-bs-1', lineId: 'batch-send-cancel', from: 'bs-submit', to: 'bs-stream-chunk', label: '异步线程池启动', kind: 'async' },
      {
        id: 'e-bs-chunk-loop',
        lineId: 'batch-send-cancel',
        from: 'bs-stream-chunk',
        to: 'bs-stream-chunk',
        label: '逐行流式分片循环（每 500 条一批 / 每 100 行查撤回）',
        kind: 'loop',
        pathHint: 'curve-top',
        loopMeta: {
          unit: '人群包数据行（500 行批量黑名单 + 500 条分片）',
          stateDelta: 'totalLines / valid / invalid / blacklisted / dispatchedBatches 递增',
          continueCondition: '未到 EOF 且 taskCancelChecker.isCancelled(taskId) == false',
          returnTarget: 'BufferedReader.readLine() 下一行',
          exitCondition: 'EOF（落 COMPLETED）/ 命中撤回（落 CANCELLED）/ 异常（落 FAILED）',
          loopType: 'iteration',
        },
      },
      { id: 'e-bs-2', lineId: 'batch-send-cancel', from: 'bs-stream-chunk', to: 'bs-consume-batch', label: 'MSG_SMS_LOW_TOPIC:BATCH', kind: 'async' },
      { id: 'e-bs-cancel-stream', lineId: 'batch-send-cancel', from: 'bs-cancel-api', to: 'bs-stream-chunk', label: '中止未读行投递', kind: 'reject' },
      { id: 'e-bs-cancel-consume', lineId: 'batch-send-cancel', from: 'bs-cancel-api', to: 'bs-consume-batch', label: 'BROADCASTING 刷新 Caffeine + Redis', kind: 'async' },
      { id: 'e-bs-ok', lineId: 'batch-send-cancel', from: 'bs-consume-batch', to: 'bs-dispatched', label: '未撤回 → 逐条外发', kind: 'main' },
      { id: 'e-bs-cut', lineId: 'batch-send-cancel', from: 'bs-consume-batch', to: 'bs-cancelled-end', label: '命中撤回 → 批量落 40', kind: 'reject' },
    ],
  },

  // =========================================================================
  // Line 3: 短信通道隔离与熔断切流
  // =========================================================================
  {
    id: 'failover-dispatch',
    name: '短信通道隔离与熔断切流',
    shortName: '熔断切流',
    summary:
      'Resilience4j 保护主通道 VENDOR_A，双通道拥有独立 HttpClient 5 连接池；严格区分「确定未送达 5001/5002」自动切流 VENDOR_B 与「读超时 5003 结果未知」禁切流落 45 防双发。',
    entrypoints: [
      'SmsChannelSender.send(task) → SmsVendorGateway.send(messageId, receiver, content)',
      'GET /api/v1/monitor/circuit-breakers（熔断器实时滑窗监控）',
    ],
    triggers: '高优/低优短信消费者抢占发送权后同步调用外部短信供应商。',
    persistencePoint:
      '外发成功立即上报 20(VENDOR_A/B + vendorMsgId) 至 MSG_LOG_TOPIC，同时 mock_vendor 在独立库写入 vendor_idempotency(uk_vendor_message)；读超时上报 45(5003 + vendorCode)。',
    completionCriteria:
      '拿到有效 vendorMsgId 推进至 20 等待异步回执；或 5003 落 45 转入对账；或主备双挂抛出可重试异常交由 RocketMQ 重投。',
    feedbackTarget: '返回 ChannelSendResult(vendorCode, vendorMsgId) 给 MessageDispatchExecutor；熔断状态流转写入 [CIRCUIT-BREAKER] 日志。',
    sharedObjects: [
      'Resilience4j CircuitBreaker: vendorA (窗口 20 / 最小 10 / 阈值 50% / 慢阈值 1000ms / OPEN 15s / HALF_OPEN 5 次)',
      'HttpClient 5 独立连接池: vendorA(max=64) / vendorB(max=64)',
      'MySQL mock_vendor.vendor_idempotency (uk_vendor_message: vendor_code + message_id)',
    ],
    canvasWidth: 1120,
    canvasHeight: 540,
    defaultNodeId: 'fd-cb-gate',
    nodes: [
      {
        id: 'fd-claim',
        lineId: 'failover-dispatch',
        stepBadge: '外发前',
        label: '过期拦截与 Redis 抢占锁',
        subtitle: 'MessageDispatchExecutor.sendAndUpdate',
        kind: 'gate',
        owner: 'mq.MessageDispatchExecutor',
        x: 24,
        y: 165,
        width: 190,
        sideEffects: ['读/写 Redis'],
        sharedWithLines: ['single-send', 'batch-send-cancel'],
        mechanism: {
          responsibility:
            '调用供应商前先检查 expireAtMillis，再以 Redis SETNX notify:dispatch:claim:{messageId} (TTL 24h) 抢占唯一外发权，防止 MQ 重复投递导致重复短信。',
          inputs: ['MessageDispatchTask', 'Redis notify:dispatch:claim:{messageId}'],
          outputs: ['抢占成功进入 SmsVendorGateway；已过期落 40(4012)；未抢到跳过 ACK'],
          stateChange: 'V5 仅写 Redis 锁（不落 MySQL status=15）；Redis 异常直接抛错交由 MQ 重投，绝不盲发。',
          failureBehavior: '若下游抛可重试异常且非末次重试，释放 Redis 锁；外发成功或 5003 超时或末次耗尽均保留锁。',
          rules: [
            {
              condition: 'now >= expireAtMillis',
              action: '抢占后落 40 / 4012，不调用网关',
              nextOutcome: '过期作废',
              codeOrStatus: '4012',
            },
            {
              condition: 'Redis SETNX 异常（如停机中断）',
              action: '向上抛异常触发 MQ 重投，绝不在无锁状态盲发',
              nextOutcome: 'msg_record 仍为 10，供应商无记录',
              codeOrStatus: '安全重投',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/RedisDispatchClaimGuard.java',
            lines: '41-75',
            symbol: 'RedisDispatchClaimGuard.tryClaim / release',
            note: 'V5 消费端外发幂等抢占锁',
            configKeys: ['notify.log-bus.claim-lock-ttl-hours (24)'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/mq/RedisDispatchClaimGuardTest.java',
          },
        ],
      },
      {
        id: 'fd-cb-gate',
        lineId: 'failover-dispatch',
        stepBadge: '熔断闸门',
        label: 'Resilience4j vendorA 闸门',
        subtitle: 'CLOSED / OPEN(15s) / HALF_OPEN(5)',
        kind: 'decision',
        owner: 'client.SmsVendorGateway',
        x: 255,
        y: 165,
        width: 215,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '统计主通道 vendorA 最近 20 次调用（至少 10 次）的失败率（>=50%）与慢调用率（>1000ms 且 >=50%）。跳闸 OPEN 后 15s 内零穿透主通道，直接抛 CallNotPermittedException 切流备通道。',
          inputs: ['vendorA 计数滑动窗口状态', 'messageId'],
          outputs: ['允许放行至 VENDOR_A 或 拒绝放行直入 fallbackToVendorB'],
          stateChange: '状态流转 CLOSED ↔ OPEN ↔ HALF_OPEN；自动开启 automaticTransitionFromOpenToHalfOpenEnabled=true。',
          failureBehavior: 'HALF_OPEN 仅放行 5 次探测请求，并发超额请求立刻被拒并切流 VENDOR_B；5 次探测通过则自愈回 CLOSED。',
          rules: [
            {
              condition: 'CLOSED（或 HALF_OPEN 有探测名额）',
              action: '放行请求进入 VENDOR_A 独立连接池',
              nextOutcome: '调用 VendorClient.sendViaVendorA',
              codeOrStatus: '放行探测',
            },
            {
              condition: 'OPEN（15s 冷却期）或 HALF_OPEN 名额耗尽',
              action: '抛 CallNotPermittedException（主通道零穿透）',
              nextOutcome: '进入 fallbackToVendorB 快速切流',
              codeOrStatus: '零穿透切流',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/client/SmsVendorGateway.java',
            lines: '31-58',
            symbol: 'SmsVendorGateway.send / fallbackToVendorB',
            note: 'Resilience4j @CircuitBreaker 保护与三路降级分支',
            configKeys: [
              'resilience4j.circuitbreaker.instances.vendorA.sliding-window-size (20)',
              'resilience4j.circuitbreaker.instances.vendorA.failure-rate-threshold (50)',
              'resilience4j.circuitbreaker.instances.vendorA.slow-call-duration-threshold (1000ms)',
              'resilience4j.circuitbreaker.instances.vendorA.wait-duration-in-open-state (15s)',
              'resilience4j.circuitbreaker.instances.vendorA.permitted-number-of-calls-in-half-open-state (5)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/client/SmsVendorGatewayTest.java',
          },
        ],
      },
      {
        id: 'fd-vendor-a',
        lineId: 'failover-dispatch',
        stepBadge: '主通道',
        label: '调用主通道 VENDOR_A',
        subtitle: '独立连接池 (64) · connect 2s / read 5s',
        kind: 'external',
        owner: 'client.VendorClient',
        x: 550,
        y: 65,
        width: 220,
        sideEffects: ['外部 HTTP 调用'],
        mechanism: {
          responsibility:
            '通过独立 HttpClient 5 连接池 POST /mock/vendor-a/send，将失败精确拆分为 5001/5002（确定未送达）与 5003（结果未知），同时更新 vendorA 熔断窗口。',
          inputs: ['messageId', 'receiver', 'content', 'vendorARestClient'],
          outputs: ['成功返回 VA_xxx；失败抛 VendorCallException(5001/5002/5003)'],
          stateChange: 'mock_vendor 侧写入 vendor_idempotency(VENDOR_A, messageId) 防重并异步推送回执。',
          failureBehavior:
            'HttpClient 5 的 ConnectTimeoutException 继承自 SocketTimeoutException，代码显式优先判定建连超时为 5002，其余读取超时/408/502/504 均归类 5003。',
          rules: [
            {
              condition: 'HTTP 200 且返回有效 vendorMsgId',
              action: '记入熔断窗口（>1000ms 记慢调用）',
              nextOutcome: '上报 20 (VENDOR_A, VA_xxx)',
              codeOrStatus: 'status=20',
            },
            {
              condition: 'HTTP 4xx/5xx（除 408/502/504）或缺少 vendorMsgId',
              action: '抛 5001 VENDOR_REJECTED（计失败）',
              nextOutcome: '允许切流 VENDOR_B',
              codeOrStatus: '5001 可切流',
            },
            {
              condition: '建连超时/拒绝/DNS/连接池借用超时',
              action: '抛 5002 VENDOR_UNREACHABLE（计失败）',
              nextOutcome: '允许切流 VENDOR_B',
              codeOrStatus: '5002 可切流',
            },
            {
              condition: 'Read timed out 或 HTTP 408/502/504',
              action: '抛 5003 VENDOR_TIMEOUT（仍计入熔断加速跳闸）',
              nextOutcome: '严禁盲切 VENDOR_B，落 45 防双发',
              codeOrStatus: '5003 禁切流',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/client/VendorClient.java',
            lines: '111-214',
            symbol: 'VendorClient.sendViaVendor / isDefinitelyNotSent',
            note: '错误码三分类与 ConnectTimeoutException 优先判定',
            configKeys: [
              'notify.vendor.vendor-a.max-total (64)',
              'notify.vendor.vendor-a.connect-timeout-ms (2000)',
              'notify.vendor.vendor-a.read-timeout-ms (5000)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/client/VendorClientTest.java',
          },
        ],
      },
      {
        id: 'fd-vendor-b',
        lineId: 'failover-dispatch',
        stepBadge: '备通道',
        label: '切流备通道 VENDOR_B',
        subtitle: '独立连接池 (64) · 零耦合隔离',
        kind: 'external',
        owner: 'client.SmsVendorGateway / VendorClient',
        x: 550,
        y: 285,
        width: 220,
        sideEffects: ['外部 HTTP 调用'],
        mechanism: {
          responsibility:
            '在 vendorA 熔断拒绝（OPEN/HALF_OPEN）或主通道明确未送达（5001/5002）时，使用完全独立的 HttpClient 5 连接池 POST /mock/vendor-b/send 承接流量。',
          inputs: ['messageId', 'receiver', 'content', 'vendorBRestClient'],
          outputs: ['成功返回 VB_xxx；备通道失败按 5001/5002/5003 上抛至 ConsumerSendBridge'],
          stateChange: 'mock_vendor 写入 vendor_idempotency(VENDOR_B, messageId)。',
          failureBehavior:
            '若备通道发生 5003 超时，VendorCallException 携带 vendorCode=VENDOR_B，确保落 45 后主动对账反查 VENDOR_B 而非误查 VENDOR_A。',
          rules: [
            {
              condition: '因 CallNotPermittedException 切流',
              action: '打 WARN「熔断器拒绝放行，快速切流」',
              nextOutcome: '无主通道调用，直发 VENDOR_B',
              codeOrStatus: 'VENDOR_B (熔断快切)',
            },
            {
              condition: '因主通道 5001/5002 切流',
              action: '打 WARN「主通道调用失败且确定未送达，降级切流」',
              nextOutcome: '单次降级改发 VENDOR_B',
              codeOrStatus: 'VENDOR_B (单次降级)',
            },
          ],
          specVsImplNote: {
            spec: '主通道慢/挂不得拖垮备通道，且切流过程对上游无感。',
            impl: 'msg_record 仅记录最终 vendor_code=VENDOR_B，不记录切流原因（熔断快切 vs 单次降级），需结合日志或熔断监控区分（见 RQ-5）。',
          },
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/client/SmsVendorGateway.java',
            lines: '41-63',
            symbol: 'SmsVendorGateway.fallbackToVendorB',
            note: '区分熔断拒放、5003 禁切与 5001/5002 降级切流',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/client/VendorFailoverIntegrationTest.java',
          },
        ],
      },
      {
        id: 'fd-accepted-20',
        lineId: 'failover-dispatch',
        stepBadge: '状态 20',
        label: '上报 20 通道已受理',
        subtitle: '保留 Redis 抢占锁，等待回执收敛',
        kind: 'terminal',
        owner: 'MessageDispatchExecutor',
        x: 865,
        y: 95,
        width: 230,
        sideEffects: ['投递 RocketMQ'],
        sharedWithLines: ['callback-logbus'],
        mechanism: {
          responsibility:
            '供应商返回有效 vendorMsgId 后，上报 status=20(vendorCode, vendorMsgId) 至 MSG_LOG_TOPIC 并 ACK 消费消息。此后即使回写异常也绝不触发重投。',
          inputs: ['ChannelSendResult(VENDOR_A/B, vendorMsgId)'],
          outputs: ['MsgLogEvent.vendorAccepted(20)'],
          stateChange: '保留 Redis 抢占锁；后续由异步回执（Push）或 DeliveryReconciler（Pull）收敛为 30/40。',
          failureBehavior: '若此处发 20 失败或停机前未刷盘，msg_record 仍停留在 10，依赖回执推进或人工核对（见 RQ-1）。',
          rules: [
            {
              condition: '拿到 vendorMsgId',
              action: '上报 20 事件并保留抢占锁，正常返回 ACK',
              nextOutcome: '转入异步回执与日志归档线',
              codeOrStatus: '20 VENDOR_ACCEPTED',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/MessageDispatchExecutor.java',
            lines: '109-118',
            symbol: 'MessageDispatchExecutor.sendAndUpdate (markSendSucceeded)',
            note: '外发成功后任何回写异常都不重投，严防双发',
          },
        ],
      },
      {
        id: 'fd-unknown-45',
        lineId: 'failover-dispatch',
        stepBadge: '防双发 45',
        label: '禁切流禁重投 → 落 45 结果未知',
        subtitle: 'errorCode=5003 · 排入 30s 后主动查单',
        kind: 'terminal',
        owner: 'ConsumerSendBridge / DeliveryReconciler',
        x: 865,
        y: 285,
        width: 230,
        sideEffects: ['投递 RocketMQ'],
        sharedWithLines: ['self-heal-reconcile'],
        mechanism: {
          responsibility:
            '收到 5003 VENDOR_TIMEOUT 时，SmsVendorGateway 原样上抛禁止切流 VENDOR_B，ConsumerSendBridge 保留抢占锁不重投，上报 status=45 + vendorCode + next_query_time=NOW()+30s 并直接 ACK。',
          inputs: ['VendorCallException(5003, vendorCode)'],
          outputs: ['MsgLogEvent.unknown(45, vendorCode, 5003, delay=30s)'],
          stateChange: '非终态 45：等待供应商迟到异步回执，或 30s 后由 DeliveryReconciler 按 vendorCode 精确反查收敛。',
          failureBehavior: '绝不盲目重投或跨通道补发，彻底封堵超时双发资损。',
          rules: [
            {
              condition: 'cause 为 5003 VENDOR_TIMEOUT',
              action: '不释放锁、不切备通道、不重投，落 45 并记录超时通道编码',
              nextOutcome: '转入回执推送或主动对账收敛',
              codeOrStatus: '45 UNKNOWN (5003)',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/client/SmsVendorGateway.java',
            lines: '50-54',
            symbol: 'SmsVendorGateway.fallbackToVendorB (!isRetryable)',
            note: '5003 禁止盲切 VENDOR_B',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/ConsumerSendBridge.java',
            lines: '52-63',
            symbol: 'ConsumerSendBridge.handleFailure (!isRetryable)',
            note: '记录超时 vendorCode 并上报 45 结果未知后直接 ACK',
            configKeys: ['notify.status.unknown-initial-query-delay-seconds (30)'],
          },
        ],
      },
    ],
    edges: [
      { id: 'e-fd-1', lineId: 'failover-dispatch', from: 'fd-claim', to: 'fd-cb-gate', label: '抢占成功', kind: 'main' },
      { id: 'e-fd-a', lineId: 'failover-dispatch', from: 'fd-cb-gate', to: 'fd-vendor-a', label: '放行主通道', kind: 'main' },
      { id: 'e-fd-open', lineId: 'failover-dispatch', from: 'fd-cb-gate', to: 'fd-vendor-b', label: 'OPEN/限流 零穿透', kind: 'branch' },
      { id: 'e-fd-a-ok', lineId: 'failover-dispatch', from: 'fd-vendor-a', to: 'fd-accepted-20', label: '200 VA_xxx', kind: 'main' },
      { id: 'e-fd-a-fallback', lineId: 'failover-dispatch', from: 'fd-vendor-a', to: 'fd-vendor-b', label: '5001/5002 单次降级', kind: 'branch' },
      { id: 'e-fd-a-timeout', lineId: 'failover-dispatch', from: 'fd-vendor-a', to: 'fd-unknown-45', label: '5003 禁切流', kind: 'reject' },
      { id: 'e-fd-b-ok', lineId: 'failover-dispatch', from: 'fd-vendor-b', to: 'fd-accepted-20', label: '200 VB_xxx', kind: 'main' },
      { id: 'e-fd-b-timeout', lineId: 'failover-dispatch', from: 'fd-vendor-b', to: 'fd-unknown-45', label: '备通道 5003', kind: 'reject' },
    ],
  },

  // =========================================================================
  // Line 4: 异步回执与 V5 日志总线攒批归档
  // =========================================================================
  {
    id: 'callback-logbus',
    name: '异步回执与 V5 日志总线攒批',
    shortName: '回执与攒批',
    summary:
      '发送入口、消费外发与供应商异步回执全部零写库投递 MSG_LOG_TOPIC；LitePull 手动提交位点按 100 条/500ms 攒批，经内存聚合与单向条件 SQL 免疫乱序和重复重放。',
    entrypoints: [
      'POST /api/v1/callback/sms（供应商异步送达/失败回执）',
      'MSG_LOG_TOPIC（承接 10/20/30/40/45 全状态事件）',
    ],
    triggers: 'mock-vendor 异步回调 HTTP POST，以及入口/消费端发出的状态事件；LogArchiveConsumer 单工作线程持续 poll。',
    persistencePoint:
      'LogArchiveService 在单个数据库事务内执行真批处理 UPSERT(CREATE) 与分状态条件 UPDATE，事务提交成功后再同步 persist 提交 RocketMQ 位点。',
    completionCriteria:
      'msg_record 单向推进至 30/40 终态且位点提交成功；跨批乱序未命中初始行则阶梯延迟重投（1s/5s/10s 最多 3 次）。',
    feedbackTarget: '回调接口极速返回 HTTP 200 {code:0}；归档统计保存在内存 PersistStats/ArchiveStats 与日志中。',
    sharedObjects: [
      'RocketMQ: MSG_LOG_TOPIC (DefaultLitePullConsumer autoCommit=false)',
      'MySQL: msg_record (rewriteBatchedStatements=true)',
    ],
    canvasWidth: 1120,
    canvasHeight: 540,
    defaultNodeId: 'cl-sql-upsert',
    nodes: [
      {
        id: 'cl-callback',
        lineId: 'callback-logbus',
        stepBadge: '回执入口',
        label: '接收异步回执（零查库削峰）',
        subtitle: 'POST /api/v1/callback/sms',
        kind: 'entry',
        owner: 'controller / CallbackService',
        x: 24,
        y: 120,
        width: 205,
        sideEffects: ['投递 RocketMQ'],
        mechanism: {
          responsibility:
            '校验 messageId 与 vendorMsgId 不全为空且目标状态合法（20 干扰 / 30 送达 / 40 失败）；V5 模式不查库、不直写 MySQL，直接投递 MsgLogEvent 至 MSG_LOG_TOPIC 立刻返回。',
          inputs: ['vendorCode', 'messageId', 'vendorMsgId', 'delivered / status(20/30/40)', 'failReason'],
          outputs: ['MsgLogEvent → MSG_LOG_TOPIC', 'HTTP 200 {code:0}'],
          stateChange: '仅投递 MQ 事件；V4 模式（log-bus.enabled=false）则直接查库并执行 applyDeliveryResult 条件更新。',
          failureBehavior: '若中台此时停机或连接拒绝（Connection refused），供应商回调会丢失，记录留在 10/20 等待对账（见 RQ-2）。',
          rules: [
            {
              condition: 'V5 模式且 status ∈ {20, 30, 40}',
              action: '零查库投递 MSG_LOG_TOPIC 极速返回',
              nextOutcome: '交由 LogArchiveConsumer 攒批归档',
              codeOrStatus: '20 / 30 / 40 事件',
            },
            {
              condition: 'messageId 与 vendorMsgId 均为空',
              action: '立即拒绝',
              nextOutcome: '不入队',
              codeOrStatus: '4001 BAD_REQUEST',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/controller/CallbackController.java',
            lines: '25-29',
            symbol: 'CallbackController.smsCallback',
            note: '外部供应商异步回执接收端点',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/CallbackService.java',
            lines: '56-109',
            symbol: 'CallbackService.handleSmsCallback / publishCallbackEvent',
            note: 'V5 零查库削峰投递与 V4 同步单向更新分流',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/controller/CallbackLogBusIntegrationTest.java',
          },
        ],
      },
      {
        id: 'cl-lite-pull',
        lineId: 'callback-logbus',
        stepBadge: '攒批拉取',
        label: 'LitePull 双阈值攒批与手动提交',
        subtitle: 'LogArchiveConsumer（100 条 / 500ms）',
        kind: 'async_boundary',
        owner: 'mq.consumer.LogArchiveConsumer',
        x: 270,
        y: 120,
        width: 225,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '单工作线程拉取 MSG_LOG_TOPIC（autoCommit=false），攒满 100 条或首条等待 >=500ms 触发一次刷盘；仅在 DB 事务成功后同步 persist 提交精确位点，防止先 ACK 后落库丢数据。',
          inputs: ['MSG_LOG_TOPIC 原始消息（10/20/30/40/45）'],
          outputs: ['切片 List<MsgLogEvent> (<=100 条) → LogArchiveService'],
          stateChange: '刷盘失败保留缓冲并指数退避（500ms→5000ms），不提交位点；反序列化毒消息单条隔离告警并推进其位点防阻塞。',
          failureBehavior: 'SmartLifecycle 高阶段停机（LIFECYCLE_PHASE）先排空本地缓冲再停数据源；但未拉取或晚到事件仍可能滞留在停机窗口。',
          rules: [
            {
              condition: 'bufferedValidCount >= 100',
              action: '触发 SIZE 刷盘',
              nextOutcome: '执行批内聚合与批量 SQL',
              codeOrStatus: 'SIZE flush',
            },
            {
              condition: '首条滞留 >= 500ms',
              action: '触发 TIME 刷盘',
              nextOutcome: '保证低流量下 <=500ms 可查',
              codeOrStatus: 'TIME flush',
            },
            {
              condition: '刷盘异常（DB 抖动）',
              action: '保留缓冲不提交位点，指数退避重试',
              nextOutcome: '零丢数据，不撑爆堆内存',
              codeOrStatus: '退避重试',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/mq/consumer/LogArchiveConsumer.java',
            lines: '227-420',
            symbol: 'LogArchiveConsumer.stepOnce / flushNextSlice / drainOnShutdown',
            note: '双阈值攒批、毒消息隔离、先落库后同步提交位点',
            configKeys: [
              'notify.log-bus.archive-batch-size (100)',
              'notify.log-bus.archive-flush-interval-ms (500)',
              'notify.log-bus.archive-pull-batch-size (32)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/mq/consumer/LogArchiveConsumerTest.java',
          },
        ],
      },
      {
        id: 'cl-aggregator',
        lineId: 'callback-logbus',
        stepBadge: '批内聚合',
        label: '内存批内合并与终态互斥',
        subtitle: 'MsgLogEventAggregator（纯内存无 IO）',
        kind: 'process',
        owner: 'service.MsgLogEventAggregator',
        x: 535,
        y: 120,
        width: 220,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '同一批内先建 vendorMsgId→messageId 映射，再按 messageId 合并重复/乱序事件：吸收 CREATE 必填字段、推进至最高合法状态，30 与 40 终态互不覆盖（先到胜出），并按主键排序防死锁。',
          inputs: ['List<MsgLogEvent>（同批可能同时含 10 + 20 + 30 或 30 先于 10）'],
          outputs: ['createEvents（含建单 UPSERT）', 'messageIdTransitions', 'vendorMsgIdTransitions'],
          stateChange: '无 IO；同批内 30 先到、10 后到会合并成一条直接写入 status=30 的 CREATE UPSERT！',
          failureBehavior: '缺必填字段或非法状态事件单条跳过告警，不污染整批刷盘。',
          rules: [
            {
              condition: '当前为 30 或 40 终态，收到另一终态（30 vs 40）',
              action: 'isConflictingTerminal 忽略冲突事件，不污染失败原因或通道字段',
              nextOutcome: '先到达的终态不可逆胜出',
              codeOrStatus: '终态互斥锁',
            },
            {
              condition: '当前为 10/15/20/45，目标为 30/40',
              action: 'canTransition=true 合法推进（30 清空错误码与调度时间）',
              nextOutcome: '推进至终态',
              codeOrStatus: '合法跃迁',
            },
            {
              condition: '当前 >=20 或 45，收到迟到/干扰 20',
              action: 'canTransition=false 忽略（仅允许补全缺失的 vendorMsgId）',
              nextOutcome: '绝不状态回退',
              codeOrStatus: '防回退拦截',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/MsgLogEventAggregator.java',
            lines: '74-195',
            symbol: 'MsgLogEventAggregator.canTransition / aggregate',
            note: '同批 vendorMsgId 关联、乱序合并与终态互斥规则引擎',
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/MsgLogEventAggregatorTest.java',
          },
        ],
      },
      {
        id: 'cl-sql-upsert',
        lineId: 'callback-logbus',
        stepBadge: '单向落库',
        label: '真批处理 UPSERT & 条件 UPDATE',
        subtitle: 'rewriteBatchedStatements=true',
        kind: 'storage',
        owner: 'service.LogArchiveService',
        x: 800,
        y: 120,
        width: 245,
        sideEffects: ['写 MySQL'],
        mechanism: {
          responsibility:
            '单事务内先执行批量 INSERT ... ON DUPLICATE KEY UPDATE（status 置末位保证从左到右按旧 status 判定单向条件，且校验 message_id=VALUES(message_id) 防 uk_biz_id 误覆写），再按目标状态执行 JDBC 批量条件 UPDATE。',
          inputs: ['AggregatedBatch'],
          outputs: ['MySQL msg_record 更新 + 未命中(affected=0)的推进事件列表'],
          stateChange:
            '所有条件更新携带 WHERE status NOT IN (30, 40) AND ...，数据库层二次锁死单向状态机。将 Com_insert 与 Com_commit 压降 97%~98.5%。',
          failureBehavior: '单事务失败整批回滚，交由 LogArchiveConsumer 保留位点退避重试。',
          rules: [
            {
              condition: 'affected > 0（更新生效）',
              action: '计入 transitionUpdatesApplied',
              nextOutcome: '流水状态成功推进',
              codeOrStatus: '落库成功',
            },
            {
              condition: 'affected == 0 且反查 DB 已处终态/更高状态',
              action: '判定迟到 20 或重复/干扰回调，静默丢弃',
              nextOutcome: '计入 staleTransitionsIgnored',
              codeOrStatus: '静默免疫',
            },
            {
              condition: 'affected == 0 且反查 DB 尚无基础行',
              action: '判定跨批次乱序（30/20 先于 10 到达）',
              nextOutcome: '事务提交后触发延迟重投循环',
              codeOrStatus: '跨批乱序兜底',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LogArchiveService.java',
            lines: '64-143',
            symbol: 'LogArchiveService.SQL_BATCH_UPSERT_CREATE',
            note: '无额外 ? 占位符以触发 MySQL 真多值重写；status 放末位防覆盖',
            configKeys: ['spring.datasource.url (rewriteBatchedStatements=true)'],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/LogArchiveServiceIntegrationTest.java',
          },
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LogArchiveService.java',
            lines: '258-314',
            symbol: 'LogArchiveService.executeDatabasePhase',
            note: '仅对 affected=0 事件批量反查区分「终态免疫」与「跨批乱序」',
          },
        ],
      },
      {
        id: 'cl-ooo-redeliver',
        lineId: 'callback-logbus',
        stepBadge: '跨批兜底',
        label: '跨批次乱序阶梯延迟重投',
        subtitle: 'delayLevel [1=1s, 2=5s, 3=10s] · 上限 3 次',
        kind: 'decision',
        owner: 'service.LogArchiveService',
        x: 535,
        y: 345,
        width: 255,
        sideEffects: ['投递 RocketMQ'],
        mechanism: {
          responsibility:
            '在 DB 事务提交之后（不占数据库连接）将未找到基础行的推进事件递增 redeliveryCount 并延迟重投至 MSG_LOG_TOPIC，等待 10 初始事件落库闭环。',
          inputs: ['DbBatchOutcome.toRedeliver'],
          outputs: ['延迟 MsgLogEvent(redeliveryCount+1) 或 超限告警放弃'],
          stateChange: '最多重投 3 次（1s → 5s → 10s），超过上限记录 [ALERT] 并计入 outOfOrderDropped 防止死循环。',
          failureBehavior: '若入口 10 事件彻底丢失（见 MqDispatchHandler 告警点），此处重投 3 次后将告警放弃。',
          rules: [
            {
              condition: 'redeliveryCount < 3',
              action: '按 delayLevel [1,2,3] 延迟重投 MSG_LOG_TOPIC',
              nextOutcome: '回到 LogArchiveConsumer 下一轮消费',
              codeOrStatus: '延迟重投 (1s/5s/10s)',
            },
            {
              condition: 'redeliveryCount >= 3',
              action: '打 [ALERT] 告警并放弃，防毒消息无限循环',
              nextOutcome: '计入 outOfOrderDropped',
              codeOrStatus: '[ALERT] 超限放弃',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LogArchiveService.java',
            lines: '537-558',
            symbol: 'LogArchiveService.redeliverOutOfOrder',
            note: '跨批次乱序阶梯延迟重投及超限告警放弃',
            configKeys: [
              'notify.log-bus.archive-max-out-of-order-redeliveries (3)',
              'notify.log-bus.archive-out-of-order-delay-levels ([1, 2, 3])',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/LogBusOutOfOrderAndReplayIntegrationTest.java',
          },
        ],
      },
      {
        id: 'cl-stale-drop',
        lineId: 'callback-logbus',
        stepBadge: '免疫丢弃',
        label: '重复/乱序干扰回执静默免疫',
        subtitle: 'DB 已达 30/40 或更高状态 → 不覆写',
        kind: 'terminal',
        owner: 'service.LogArchiveService',
        x: 840,
        y: 345,
        width: 235,
        sideEffects: ['无持久化'],
        mechanism: {
          responsibility:
            '对重复推送、迟到的 20 通道已受理、或已送达 30 后到达的伪造/晚到 40 失败回执，经单向状态机判定后静默丢弃，确保零回退、零脏写。',
          inputs: ['affected==0 且 !canTransition(dbStatus, targetStatus)'],
          outputs: ['staleTransitionsIgnored++'],
          stateChange: '数据库记录保持原状不变。',
          failureBehavior: '无副作用，直接提交消费位点。',
          rules: [
            {
              condition: 'dbStatus ∈ {30, 40}',
              action: '拒绝一切状态覆写',
              nextOutcome: '终态严格守恒',
              codeOrStatus: 'staleIgnored',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LogArchiveService.java',
            lines: '275-309',
            symbol: 'LogArchiveService.executeDatabasePhase (staleIgnored)',
            note: '批量反查确认已处终态/更高状态后安全丢弃',
          },
        ],
      },
    ],
    edges: [
      { id: 'e-cl-1', lineId: 'callback-logbus', from: 'cl-callback', to: 'cl-lite-pull', label: 'MSG_LOG_TOPIC', kind: 'async' },
      { id: 'e-cl-2', lineId: 'callback-logbus', from: 'cl-lite-pull', to: 'cl-aggregator', label: '100条/500ms', kind: 'main' },
      { id: 'e-cl-3', lineId: 'callback-logbus', from: 'cl-aggregator', to: 'cl-sql-upsert', label: '批量 UPSERT/UPDATE', kind: 'main' },
      { id: 'e-cl-stale', lineId: 'callback-logbus', from: 'cl-sql-upsert', to: 'cl-stale-drop', label: 'affected=0 且已达终态/更高态', kind: 'branch' },
      { id: 'e-cl-ooo', lineId: 'callback-logbus', from: 'cl-sql-upsert', to: 'cl-ooo-redeliver', label: 'affected=0 且 DB 无基础行', kind: 'branch' },
      {
        id: 'e-cl-ooo-loop',
        lineId: 'callback-logbus',
        from: 'cl-ooo-redeliver',
        to: 'cl-lite-pull',
        label: '跨批乱序延迟重投循环（1s→5s→10s）',
        kind: 'loop',
        pathHint: 'curve-bottom',
        loopMeta: {
          unit: '单条未命中基础行的 MergedLogEvent',
          stateDelta: 'redeliveryCount 0→1→2→3，delayLevel 1→2→3',
          continueCondition: 'DB 仍未查到基础行且 redeliveryCount < 3',
          returnTarget: '延迟投递回 MSG_LOG_TOPIC → LogArchiveConsumer',
          exitCondition: '10 落库后更新命中 / 已达终态丢弃 / 超 3 次告警放弃',
          loopType: 'retry',
        },
      },
    ],
  },

  // =========================================================================
  // Line 5: 异常扫尾与主动查单对账
  // =========================================================================
  {
    id: 'self-heal-reconcile',
    name: '异常扫尾与主动查单对账',
    shortName: '扫尾与对账',
    summary:
      '两条独立调度线程隔离运行：LocalStatusReaper 纯本地扫尾（10 过期/滞留、15 超时、45 邮件兜底、40 阶梯补投），DeliveryReconciler 专责 20/45 短信外部主动反查，共享 5 道统一补偿护栏。',
    entrypoints: [
      'LocalStatusReaper.reapLocalStatuses()（@Scheduled 每 60s 纯本地 DB+MQ）',
      'DeliveryReconciler.reconcileAll()（@Scheduled 每 60s 外部查单对账）',
      'POST /api/v1/admin/messages/{messageId}/reconcile（管理端单条手动立即对账）',
    ],
    triggers: '定时每 60s 独立线程触发，或运营在流水抽屉对 20/45 短信点击「立即查单对账」。',
    persistencePoint:
      '通过 MySQL CAS 条件更新推进状态（claimForRequeue 退回 10 + requeue_count++，或 promote 45→20，或收敛 30/40），并同步刷新 next_query_time / next_retry_time。',
    completionCriteria:
      '每条滞留/未知/可重试失败记录最终收敛至不可逆 30 或 40（含查单耗尽 5003、补投耗尽、过期 4012、撤回）。',
    feedbackTarget: '更新 msg_record 与 [ALERT] 日志；手动对账返回 {previousStatus, currentStatus, vendorQueryStatus, updated}。',
    sharedObjects: [
      'MySQL: msg_record (idx_status_update_time / idx_status_next_query / idx_status_next_retry)',
      'Redis: notify:dispatch:claim:{messageId}（补投前释放） / notify:task:cancel:{taskId}',
      'HTTP GET /mock/vendor-{a|b}/messages/{messageId}',
    ],
    canvasWidth: 1120,
    canvasHeight: 540,
    defaultNodeId: 'sh-reconciler',
    nodes: [
      {
        id: 'sh-local-reaper',
        lineId: 'self-heal-reconcile',
        stepBadge: '本地扫尾',
        label: 'LocalStatusReaper 5 阶段扫尾',
        subtitle: '每 60s · 纯 DB+MQ 零外部 HTTP',
        kind: 'entry',
        owner: 'service.LocalStatusReaper',
        x: 24,
        y: 96,
        width: 235,
        sideEffects: ['写 MySQL', '投递 RocketMQ'],
        mechanism: {
          responsibility:
            '运行在独立调度线程，各阶段异常隔离：1) 10 过期作废(4012)；2) 10 滞留>300s 处置；3) 15 发送中>60s 短信转 45 立即首查 / 邮件补投；4) 45 邮件兜底；5) 40(5000/5001/5002) 到点阶梯重投。',
          inputs: ['msg_record 滞留/过期/到点重投记录（每批 500 条）'],
          outputs: ['落 40 终止 / 15→45 排入首查 / 交 CompensationPolicy 补投'],
          stateChange: '15 发送中仅在 V4 落库，V5 中 15 阶段通常无记录（外发窗口异常会表现为 10 滞留，见 RQ-1）。',
          failureBehavior: '单阶段异常 runIsolated 捕获告警，不阻断其余阶段执行。',
          rules: [
            {
              condition: 'status=10 且 expire_time <= NOW()',
              action: '直接落 40 / 4012 作废，绝不补发',
              nextOutcome: '终态 40',
              codeOrStatus: '4012',
            },
            {
              condition: 'status=10 滞留 >300s',
              action: '交 CompensationPolicy：高优直弃 40(5000)，低优/邮件护栏补投',
              nextOutcome: '注意 V5 停机滞留 10 的跨源核验（RQ-1）',
              codeOrStatus: '滞留补偿',
            },
            {
              condition: 'status=15 发送中 >60s',
              action: '短信转 45(5003, next_query_time=NOW())；邮件交护栏补投',
              nextOutcome: '短信立即交由 DeliveryReconciler 首查',
              codeOrStatus: '15→45 / 补投',
            },
            {
              condition: 'status=40(5000/5001/5002) 且 next_retry_time <= NOW()',
              action: '交 CompensationPolicy 阶梯重投（60s/300s/900s，上限 3 次）',
              nextOutcome: 'CAS 退回 10 并 syncSend MQ',
              codeOrStatus: '40 自动重投',
            },
          ],
          specVsImplNote: {
            spec: '本地过期作废与补投不得被外部供应商网络抖动拖死。',
            impl: '物理拆分为 LocalStatusReaper 与 DeliveryReconciler；但在 V5 模式下因不落 status=15，停机窗口滞留会进入「10 滞留」而非「15 转 45」。',
            divergenceWarning:
              '对低优短信，进入「10 滞留」会释放 Redis 锁并重新投递，若此时主通道熔断切 VENDOR_B 存在跨通道双发隐患（见 RQ-1）。',
          },
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/LocalStatusReaper.java',
            lines: '49-183',
            symbol: 'LocalStatusReaper.reapLocalStatuses',
            note: '5 阶段本地扫尾与异常隔离',
            configKeys: [
              'notify.status.accepted-timeout-seconds (300)',
              'notify.status.sending-timeout-seconds (60)',
              'notify.status.reap-interval-ms (60000)',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/LocalStatusReaperTest.java',
          },
        ],
      },
      {
        id: 'sh-reconciler',
        lineId: 'self-heal-reconcile',
        stepBadge: '主动对账',
        label: 'DeliveryReconciler 20/45 主动反查',
        subtitle: '每 60s + 管理端手动 · 连续 5 次失败熔断本轮',
        kind: 'entry',
        owner: 'service.DeliveryReconciler',
        x: 24,
        y: 310,
        width: 245,
        sideEffects: ['外部 HTTP 调用', '写 MySQL'],
        mechanism: {
          responsibility:
            '对超 180s 的 20 通道已受理与到点（首查 30s）的 45 结果未知 SMS 流水，按 vendorCode 路由对应独立连接池反查供应商；单轮连续 5 次查单失败立即短路保护线程。',
          inputs: ['status=20(>180s) / status=45(到点)', 'vendorCode（空默认 VENDOR_A）'],
          outputs: ['DELIVERED→30 / FAILED→40 / PENDING→退避重查 / NOT_FOUND→护栏决定'],
          stateChange:
            '45 查到 PENDING 晋升为 20 并补填 vendorMsgId；与 20 共用 query_count 退避（60/300/900/1800s，上限 5 次），耗尽保守落 40(5003)。',
          failureBehavior: '查单网络异常不误杀、不盲重发，按退避重查；若关闭 vendor-query-enabled 则 45 超 120s 保守落 40(5003/4012)。',
          rules: [
            {
              condition: '供应商返回 DELIVERED / FAILED',
              action: '经 CallbackService.applyDeliveryResult 单向收敛',
              nextOutcome: '推进至终态 30 或 40',
              codeOrStatus: '30 / 40',
            },
            {
              condition: '供应商返回 PENDING 或网络不可达',
              action: '45 遇 PENDING 晋升 20；query_count+1 排下次退避；>=5 次保守落 40(5003)',
              nextOutcome: '进入查单阶梯退避循环',
              codeOrStatus: '20/45 退避 / 5003 终止',
            },
            {
              condition: '供应商明确返回 NOT_FOUND（确未受理）',
              action: '交 CompensationPolicy（高优落 40，低优未过护栏退 10 补投）',
              nextOutcome: '安全补发或终止',
              codeOrStatus: 'NOT_FOUND 分流',
            },
            {
              condition: '单轮查单连续失败 >= 5 次',
              action: 'ConsecutiveFailureTracker 熔断本轮剩余扫描',
              nextOutcome: '保护调度线程不被外部拖死',
              codeOrStatus: '本轮短路',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/DeliveryReconciler.java',
            lines: '53-270',
            symbol: 'DeliveryReconciler.reconcileAll / reconcileSingle / applyQueryResponse',
            note: '20/45 主动反查、45→20 晋升、退避上限与连续失败短路',
            configKeys: [
              'notify.status.vendor-accepted-timeout-seconds (180)',
              'notify.status.unknown-initial-query-delay-seconds (30)',
              'notify.status.max-vendor-query-attempts (5)',
              'notify.status.vendor-query-backoff-seconds ([60,300,900,1800])',
            ],
            testFile: 'notify-core/src/test/java/com/notifyhub/core/service/DeliveryReconcilerTest.java',
          },
        ],
      },
      {
        id: 'sh-comp-policy',
        lineId: 'self-heal-reconcile',
        stepBadge: '统一护栏',
        label: 'CompensationPolicy 5 道护栏',
        subtitle: '路由 → 高优禁补 → 撤回 → 有效期 → 上限 3 次',
        kind: 'decision',
        owner: 'service.CompensationPolicy',
        x: 375,
        y: 170,
        width: 260,
        sideEffects: ['读/写 Redis', '写 MySQL', '投递 RocketMQ'],
        mechanism: {
          responsibility:
            '收口全部「退回 10 补投 vs 终态落 40」决策，按固定 5 道顺序执行护栏，并以数据库 NOW() 为统一时间基准防止应用机时钟漂移。',
          inputs: ['MsgRecord', 'fromStatus(CAS)', 'dbNow'],
          outputs: ['CAS claimForRequeue 退回 10 + 释放 Redis 锁 + syncSend MQ 或 dropToFailed/markCancelled'],
          stateChange: '仅低优短信与邮件允许后台补投（上限 3 次）；补投前必释 Redis 抢占锁并使用普通 syncSend（不复用会 INSERT 的事务发送器）。',
          failureBehavior: '高优短信（priority=1）绝不后台补投；撤回任务清空 errorCode 落 40 永不再重投；超 expire_time 落 4012。',
          rules: [
            {
              condition: '1) 缺少路由且回查模板失败',
              action: '落 40 (5000 缺少路由快照)',
              nextOutcome: '终态终止',
              codeOrStatus: '40 (5000)',
            },
            {
              condition: '2) 高优短信 (SMS + P1)',
              action: '严禁后台补投，按是否过期落 4012 或 5000',
              nextOutcome: '防过期验证码延迟骚扰',
              codeOrStatus: '40 (高优直弃)',
            },
            {
              condition: '3) bizId=TASK_xxx 且命中撤回',
              action: 'markCancelled 落 40 且清空 errorCode',
              nextOutcome: '撤回彻底止损',
              codeOrStatus: '40 (已撤回)',
            },
            {
              condition: '4) expire_time <= dbNow',
              action: '落 40 / 4012 过期作废',
              nextOutcome: '终态终止',
              codeOrStatus: '4012',
            },
            {
              condition: '5) requeue_count < 3（低优/邮件）',
              action: 'CAS 退回 10 + requeue_count+1 + 释放 Redis 锁 + syncSend 原 Topic',
              nextOutcome: '重新进入消费者外发',
              codeOrStatus: '退回 10 补投',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/CompensationPolicy.java',
            lines: '98-192',
            symbol: 'CompensationPolicy.requeueOrTerminate',
            note: '5 道统一护栏、V5 释放 Redis 抢占锁与普通 syncSend 补投',
            configKeys: [
              'notify.status.max-auto-requeue-count (3)',
              'notify.status.auto-retry-backoff-seconds ([60,300,900])',
            ],
          },
        ],
      },
      {
        id: 'sh-requeue-mq',
        lineId: 'self-heal-reconcile',
        stepBadge: '补偿重投',
        label: '释放抢占锁并重新投递 MQ',
        subtitle: 'status 退回 10 · requeue_count++',
        kind: 'async_boundary',
        owner: 'CompensationPolicy',
        x: 755,
        y: 96,
        width: 245,
        sideEffects: ['读/写 Redis', '投递 RocketMQ'],
        sharedWithLines: ['single-send'],
        mechanism: {
          responsibility:
            'CAS 更新 DB 成功后，在 V5 模式下删除 Redis 抢占锁 notify:dispatch:claim:{messageId}，并同步投递原隔离 Topic 重新触发外发。',
          inputs: ['已重置为 10 的 MsgRecord', 'RouteInfo'],
          outputs: ['MSG_SMS_LOW_TOPIC / MSG_EMAIL_TOPIC 消息'],
          stateChange: '记录回到 10（requeue_count+1），清空历史查单字段与 vendor 信息等待重新发送。',
          failureBehavior: '若 MQ 补投瞬间失败，记录保留在 10，下一轮扫尾窗口再兜底。',
          rules: [
            {
              condition: 'CAS claimForRequeue == 1',
              action: '释放旧 Redis 锁 + syncSend 业务 Topic',
              nextOutcome: '消费端重新抢占并外发',
              codeOrStatus: '10 (requeue++)',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/CompensationPolicy.java',
            lines: '146-158',
            symbol: 'CompensationPolicy.requeueOrTerminate (release & syncSend)',
            note: '补投前释放 Redis 锁防止被消费端误判重复丢弃',
          },
        ],
      },
      {
        id: 'sh-converged',
        lineId: 'self-heal-reconcile',
        stepBadge: '终态闭环',
        label: '对账或护栏收口终态（30 / 40）',
        subtitle: '清空 next_query_time 与 next_retry_time',
        kind: 'terminal',
        owner: 'CallbackService / CompensationPolicy',
        x: 755,
        y: 310,
        width: 245,
        sideEffects: ['写 MySQL'],
        sharedWithLines: ['callback-logbus'],
        mechanism: {
          responsibility:
            '无论经供应商反查确认送达/失败，还是查单/补投达到上限、过期、撤回、高优直弃，均收口为不可逆终态 30 或 40 并清空后续调度列。',
          inputs: ['对账结论或护栏终止决策'],
          outputs: ['msg_record 终态 30 / 40'],
          stateChange: '停止一切后续扫描与重投。',
          failureBehavior: '无后续调度。',
          rules: [
            {
              condition: '反查 DELIVERED',
              action: '收敛 30，清空错误码/失败原因',
              nextOutcome: '成功闭环',
              codeOrStatus: '30 DELIVERED',
            },
            {
              condition: '反查 FAILED / 查单耗尽 / 过期 / 撤回 / 补投耗尽',
              action: '收敛 40，清空调度时间',
              nextOutcome: '终态失败闭环',
              codeOrStatus: '40 FAILED',
            },
          ],
        },
        codeAnchors: [
          {
            filePath: 'notify-core/src/main/java/com/notifyhub/core/service/DeliveryReconciler.java',
            lines: '193-250',
            symbol: 'DeliveryReconciler.applyQueryResponse / handlePendingOrUnavailable',
            note: '对账收敛 30/40 与查单耗尽保守落 40(5003)',
          },
        ],
      },
    ],
    edges: [
      { id: 'e-sh-1', lineId: 'self-heal-reconcile', from: 'sh-local-reaper', to: 'sh-comp-policy', label: '10 滞留 / 15 邮件 / 45 邮件 / 40 到点', kind: 'main' },
      { id: 'e-sh-15-45', lineId: 'self-heal-reconcile', from: 'sh-local-reaper', to: 'sh-reconciler', label: '15 短信超时 → 转 45 立即首查', kind: 'branch' },
      { id: 'e-sh-notfound', lineId: 'self-heal-reconcile', from: 'sh-reconciler', to: 'sh-comp-policy', label: '供应商返回 NOT_FOUND', kind: 'branch' },
      { id: 'e-sh-direct-term', lineId: 'self-heal-reconcile', from: 'sh-reconciler', to: 'sh-converged', label: 'DELIVERED→30 / FAILED 或查单>=5次→40', kind: 'main' },
      {
        id: 'e-sh-query-loop',
        lineId: 'self-heal-reconcile',
        from: 'sh-reconciler',
        to: 'sh-reconciler',
        label: '主动查单阶梯退避（60/300/900/1800s，上限 5 次）',
        kind: 'loop',
        pathHint: 'curve-bottom',
        loopMeta: {
          unit: '单条 20 / 45 SMS 流水',
          stateDelta: 'query_count 0→1→2→3→4→5；45 遇 PENDING 晋升为 20',
          continueCondition: '返回 PENDING 或查单不可达，且 query_count + 1 < 5',
          returnTarget: '排入 next_query_time 等待下一轮定时对账',
          exitCondition: '返回 DELIVERED/FAILED / NOT_FOUND 分流 / 达 5 次落 40(5003)',
          loopType: 'scheduled_sweep',
        },
      },
      { id: 'e-sh-requeue', lineId: 'self-heal-reconcile', from: 'sh-comp-policy', to: 'sh-requeue-mq', label: '通过 5 道护栏（低优/邮件，次数<3）', kind: 'main' },
      { id: 'e-sh-drop', lineId: 'self-heal-reconcile', from: 'sh-comp-policy', to: 'sh-converged', label: '高优直弃 / 已撤回 / 4012 过期 / 次数>=3', kind: 'reject' },
      {
        id: 'e-sh-requeue-loop',
        lineId: 'self-heal-reconcile',
        from: 'sh-requeue-mq',
        to: 'sh-local-reaper',
        label: '40 自动重投闭环（60s→300s→900s，上限 3 次）',
        kind: 'loop',
        pathHint: 'curve-top',
        loopMeta: {
          unit: '单条低优短信或邮件流水',
          stateDelta: 'requeue_count 0→1→2→3',
          continueCondition: '补投后再次重试耗尽落 40(5000/5001/5002) 且未过期/未撤回且次数 < 3',
          returnTarget: '到达 next_retry_time 后由 LocalStatusReaper 再次捞起',
          exitCondition: '补投成功(30) / 过期(4012) / 撤回 / requeue_count == 3 终止',
          loopType: 'scheduled_sweep',
        },
      },
    ],
  },
]

// =========================================================================
// Structured Review Questions (把问题放到发生的位置)
// =========================================================================
export const REVIEW_QUESTIONS: ReviewQuestionSpec[] = [
  {
    id: 'RQ-1',
    lineId: 'callback-logbus',
    nodeId: 'cl-sql-upsert',
    severity: 'high',
    title: '同为 msg_record status=10，消息究竟「从未外发」还是「其实已送达但 20/30 未刷盘」？',
    surfaceSymptom:
      '在中台流水表 msg_record 中，MSG_67c22782... 与 MSG_a805412b... 呈现完全相同的字段：status=10、vendor_code=NULL、vendor_msg_id=NULL、error_code=NULL。',
    expectedSpec:
      '已外发但未收到回执的消息应体现为 15（发送中）或 20（通道已受理），以便扫尾线程将其转 45 主动对账而非直接补投重发。',
    expectedSource: 'MsgStatus 注释契约 & LocalStatusReaper.handleStaleSending 设计边界',
    divergencePoint:
      'V5 日志总线模式取消了 DB 10→15 行锁（改由 Redis SETNX 承担）。当消费端外发 VENDOR_A 成功但在 20 事件刷盘前遇到进程停机，DB 停留在 10；而抢占锁阶段 Redis 中断同样停留在 10。两者在仅查 msg_record 时完全不可区分！',
    distinguishingEvidence: [
      'mock_vendor.vendor_idempotency：MSG_67c22782 已存在 VENDOR_A (status=1, delivery_status=1)；MSG_a805412b 查无记录。',
      'logs/notify-core.log：MSG_67c22782 打印「短信发送成功 VA_5e2ea26a...」；MSG_a805412b 打印「Redis command interrupted」。',
      'logs/mock-vendor.log：MSG_67c22782 的异步回调报 Connection refused（命中停机窗口）。',
    ],
    evidenceGap:
      '风险提示：服务重启超过 300s 后，LocalStatusReaper.requeueStaleAccepted 对低优 10 滞留会调用 CompensationPolicy 释放 Redis 锁并重新投递；若此时 VENDOR_A 恰好熔断切流 VENDOR_B，因 vendor_idempotency 唯一键含 vendor_code，存在跨通道二次触达风险。且仅靠管理端 /api/v1/admin/messages 无法看到 vendor_idempotency。',
    sampleRunIds: ['MSG_67c2278275474804a6e78b90195a62eb', 'MSG_a805412b813d4687a662ee6334a69423'],
    contrastPairs: [
      {
        leftRunId: 'MSG_67c2278275474804a6e78b90195a62eb',
        leftLabel: 'status=10（实测已送达）',
        rightRunId: 'MSG_a805412b813d4687a662ee6334a69423',
        rightLabel: 'status=10（实测未外发）',
        whyCompare: '同为 msg_record status=10，但供应商侧真相完全相反',
      },
    ],
  },
  {
    id: 'RQ-2',
    lineId: 'self-heal-reconcile',
    nodeId: 'sh-reconciler',
    severity: 'high',
    title: '中台停在 status=20（通道已受理），是供应商尚未投递，还是异步回执丢失？',
    surfaceSymptom:
      '本地库中留存 11 条 status=20（vendor_code=VENDOR_A, query_count=0）记录，单看 msg_record 像是通道仍在投递中。',
    expectedSpec:
      '供应商投递完成后异步 POST /api/v1/callback/sms 推进至 30；若回执丢失，应由 DeliveryReconciler 在 180s 后主动反查收敛。',
    expectedSource: 'DeliveryReconciler（Push + Pull 闭环）& CallbackService',
    divergencePoint:
      '回执发送时若 notify-core 正在停机或网络抖动，mock-vendor 侧投递已完成但 HTTP 回调 Connection refused。',
    distinguishingEvidence: [
      'mock_vendor.vendor_idempotency：MSG_66966ecb... 实际 delivery_status=1 (DELIVERED)。',
      'logs/mock-vendor.log：明确记录「异步回调notify-core失败: Connection refused」。',
      'msg_record.query_count == 0：证实停机后 DeliveryReconciler 尚未运行主动反查。',
    ],
    evidenceGap:
      '当前本地库 query_count > 0 为 0 条，主动反查收敛 20→30 的实际定时执行尚无本地实测记录（仅静态机制与单测验证）。',
    sampleRunIds: ['MSG_66966ecb01d84c07a1cf6febe432df00', 'MSG_67c2278275474804a6e78b90195a62eb'],
  },
  {
    id: 'RQ-3',
    lineId: 'failover-dispatch',
    nodeId: 'fd-unknown-45',
    severity: 'high',
    title: '触发 5003 读超时落 status=45，主通道到底受理了没有？禁切流真的避免双发了吗？',
    surfaceSymptom:
      'MSG_7aca172c... 在 msg_record 中表现为 status=45、error_code=5003、vendor_code=VENDOR_A、vendor_msg_id=NULL。',
    expectedSpec:
      '读超时（5003）属于结果未知，严禁切流 VENDOR_B 与自动重投，必须落 45 等待回执或 30s 后按 vendor_code 精确反查。',
    expectedSource: 'SmsVendorGateway.fallbackToVendorB & ConsumerSendBridge 防双发规范',
    divergencePoint:
      '客户端在 5000ms（read-timeout-ms=5000）断开读等待，但此时供应商服务端可能已受理并正在处理该短信。',
    distinguishingEvidence: [
      'logs/notify-core.log：21:18:02.781 消费 → 21:18:07.790（精确 +5009ms）Read timed out → 网关明确拦截「禁止盲切 VENDOR_B 防重复发送」。',
      'mock_vendor.vendor_idempotency：确实存在 (VENDOR_A, MSG_7aca172c...) status=1, delivery_status=0 (PENDING)，且 VENDOR_B 无记录！',
    ],
    evidenceGap:
      '实测证实了「禁切流成功避免双发」，但因服务于 21:18:13 停止，尚未满 30s 触发首次主动反查（query_count=0），45→20 晋升或 45→30 对账收敛需启动服务后继续观察。',
    sampleRunIds: ['MSG_7aca172c3a7548679f7e2ee3aa425394'],
  },
  {
    id: 'RQ-4',
    lineId: 'single-send',
    nodeId: 'ss-intercept-end',
    severity: 'medium',
    title: '消息没送达：前置责任链拦截（零落库）与 status=40 的 4 类失败如何区分？',
    surfaceSymptom:
      '用户反馈没收到短信：有的在 msg_record 里根本查不到，有的查到 status=40，但有的会后台重投、有的永久放弃。',
    expectedSpec:
      '1~5 关风控拦截（4001~4010）零落库并释放 bizId（4005 除外）；仅入队后的失败才写 msg_record 40，且 4012 过期、群发撤回、高优耗尽绝不重投，仅低优/邮件 5000/5001/5002 排入阶梯补投。',
    expectedSource: 'IdempotencyHandler / BlacklistHandler / CompensationPolicy',
    divergencePoint:
      '第 5 关前拦截直接抛异常返回，不发 MQ 也不写库；第 6 关之后才进入 msg_record，按 errorCode 与 priority 决定是否写 next_retry_time。',
    distinguishingEvidence: [
      'INTERCEPT_CHAOS_F3_PROMO_bd7e8faf：notify-core.log 命中黑名单拦截，msg_record 0 条；同手机号高优 MSG_857fe4a9... 跳过黑名单送达 30。',
      'MSG_fec5d7c4...：status=40, error_code=4012（expire_time 早于消费时间，零外发）。',
      'MSG_fd928582...：status=40, error_code=NULL, fail_reason=群发任务已撤回（永不进 40 重投）。',
    ],
    evidenceGap:
      '入口 1~5 关正常放行时不打印逐关 INFO 日志；前置拦截 4001/4004/4007/4010 也不写库，若无网关访问日志或应用日志，事后无法仅凭数据库回溯拦截明细。',
    sampleRunIds: [
      'INTERCEPT_CHAOS_F3_PROMO_bd7e8faf',
      'MSG_857fe4a93fd246d2be77453297400644',
      'MSG_6786cf7a775347c091d7a0653f1e2e77',
      'MSG_fec5d7c44dfa437c84c322a7b96c9ef1',
      'MSG_fd928582a1e74243b8b357a3dd8951ec',
    ],
    contrastPairs: [
      {
        leftRunId: 'MSG_857fe4a93fd246d2be77453297400644',
        leftLabel: '同黑名单号 · 高优 P1（跳过送达 30）',
        rightRunId: 'INTERCEPT_CHAOS_F3_PROMO_bd7e8faf',
        rightLabel: '同黑名单号 · 低优 P2（第 5 关拦截零落库）',
        whyCompare: '同一黑名单手机号，优先级决定放行或零落库拒单',
      },
    ],
  },
  {
    id: 'RQ-5',
    lineId: 'failover-dispatch',
    nodeId: 'fd-vendor-b',
    severity: 'medium',
    title: '同样落库 status=30 + vendor_code=VENDOR_B，是「主通道单次报错降级」还是「熔断器零穿透快切」？',
    surfaceSymptom:
      '全库共有 2,839 条 status=30, vendor_code=VENDOR_B 记录，单看 msg_record 与 vendor_idempotency 完全无法判断主通道是否被调用过。',
    expectedSpec:
      'CLOSED 期主通道 5001/5002 触发单次降级；跳闸 OPEN 或 HALF_OPEN 限流后必须零穿透 VENDOR_A 直接快切 VENDOR_B。',
    expectedSource: 'SmsVendorGateway.fallbackToVendorB & Resilience4j 配置',
    divergencePoint:
      'SmsVendorGateway 在收到 CallNotPermittedException（熔断拒绝）与 VendorCallException(5001/5002) 时均走 fallbackToVendorB，但前者跳过 VENDOR_A HTTP 调用（耗时 ~3ms），后者先经历一次 VENDOR_A 请求失败（耗时 ~198ms）。',
    distinguishingEvidence: [
      'MSG_df8e6322...：logs/notify-core.log 先报「调用VENDOR_A返回异常状态: 500」，再「降级切流至备用通道 VENDOR_B」（总耗时 ~237ms）。',
      'MSG_68a631fe...：logs/notify-core.log 直接报「CircuitBreaker vendorA is OPEN」，零穿透主通道（仅 3ms 切流，总耗时 ~41ms）。',
      'MSG_e31fccf2...：logs/notify-core.log 报「vendorA is HALF_OPEN and does not permit further calls」切流。',
    ],
    evidenceGap:
      'msg_record 未持久化 failover_reason 或熔断态快照；仅连在线 /api/v1/admin/messages 审阅历史单条时，若无配套日志无法判定是单次降级还是熔断快切（工作台显式标为未知）。',
    sampleRunIds: [
      'MSG_df8e63221e2f49e99619169c33867d62',
      'MSG_68a631fe447548b99720d443aeaa3d44',
      'MSG_e31fccf21b524337a1714245b9fe74dd',
    ],
    contrastPairs: [
      {
        leftRunId: 'MSG_df8e63221e2f49e99619169c33867d62',
        leftLabel: '30 + VENDOR_B（CLOSED 报错 500 降级）',
        rightRunId: 'MSG_68a631fe447548b99720d443aeaa3d44',
        rightLabel: '30 + VENDOR_B（OPEN 零穿透快切）',
        whyCompare: '最终数据库完全一致，但主通道穿透次数与耗时截然不同',
      },
    ],
  },
  {
    id: 'RQ-6',
    lineId: 'callback-logbus',
    nodeId: 'cl-ooo-redeliver',
    severity: 'medium',
    title: 'V5 异步日志总线下，30 先于 10 到达或 10 事件丢失时，流水会不会卡丢或被乱序回退？',
    surfaceSymptom:
      'V5 入口先发业务 Topic 再发 10 日志事件，消费端和回执端并发向 MSG_LOG_TOPIC 上报 20/30/40，天然存在乱序与重放。',
    expectedSpec:
      '同批乱序由 MsgLogEventAggregator 合并吸收；跨批 30 先于 10 经 [1s,5s,10s] 阶梯重投闭环；终态 30/40 互斥且不可逆。',
    expectedSource: 'LogArchiveService / MsgLogEventAggregator / MqDispatchHandler',
    divergencePoint:
      'MqDispatchHandler 在业务 MQ 成功而 10 事件两次投递失败时故意仅打 [ALERT] 不抛异常（防止双发）。若 10 确实永久丢失，后续 20/30 在跨批重投 3 次后将命中上限并被 outOfOrderDropped 丢弃。',
    distinguishingEvidence: [
      '静态实现核对：SQL_BATCH_UPSERT_CREATE 将 status 置末位，配合 WHERE status NOT IN (30,40) 严格防回退。',
      '自动化集成测试：LogBusOutOfOrderAndReplayIntegrationTest 验证了同批/跨批乱序与 5x 并发重放。',
    ],
    evidenceGap:
      '当前本地数据库与日志中未捕获到跨批延迟重投或 10 事件丢失告警记录；运行态该分支标记为「未观测」，需通过模拟延迟 20 或重放回执演练实测。',
    sampleRunIds: ['MSG_67c2278275474804a6e78b90195a62eb'],
  },
  {
    id: 'RQ-7',
    lineId: 'batch-send-cancel',
    nodeId: 'bs-consume-batch',
    severity: 'info',
    title: '群发撤回后，如何核对「任务元数据」与「实际落库明细」的守恒关系及历史数据断层？',
    surfaceSymptom:
      'msg_record 中有 19,373 条「群发任务已撤回」流水，但 msg_batch_task 表中仅有 3 条任务元数据（COMPLETED 5000 / FAILED 605 / CANCELLED 1），且 TASK_168e9717... 在任务表中查无记录。',
    expectedSpec:
      '新提交的群发任务应持久化 msg_batch_task，并与 msg_record(biz_id LIKE taskId_%) 双向核对「已送达 + 撤回拦截 + 其他失败 + 在途 == dispatched_items」。',
    expectedSource: 'ADR-0003 msg_batch_task 持久化 & BatchDispatchProcessor 撤回守恒',
    divergencePoint:
      '19,373 条撤回流水产自 2026-12-13 的 V5 综合压测（当时 msg_batch_task 尚未建表或未写入），而 12-17 的 TASK_66de9cbc...（5000 条）同时拥有完整任务表和流水明细。',
    distinguishingEvidence: [
      'msg_batch_task：TASK_66de9cbc... (COMPLETED, dispatched_items=5000) 可与流水及日志双向关联。',
      'MSG_fd928582... (bizId=TASK_168e9717..._19700)：msg_record 有撤回流水，但 msg_batch_task 为空，展示历史跨表证据断层。',
    ],
    evidenceGap:
      '本地快照不具备 12-13 历史群发任务的 Redis 状态与任务主表，不能将历史缺失误判为「撤回失败」。',
    sampleRunIds: ['MSG_fd928582a1e74243b8b357a3dd8951ec', 'MSG_e31fccf21b524337a1714245b9fe74dd'],
  },
]

export function getBusinessLine(lineId: string): BusinessLineSpec {
  return BUSINESS_LINES.find((l) => l.id === lineId) ?? BUSINESS_LINES[0]
}

export function findNodeById(nodeId: string): { line: BusinessLineSpec; node: BusinessLineSpec['nodes'][number] } | null {
  for (const line of BUSINESS_LINES) {
    const node = line.nodes.find((n) => n.id === nodeId)
    if (node) return { line, node }
  }
  return null
}
