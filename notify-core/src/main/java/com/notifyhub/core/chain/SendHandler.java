package com.notifyhub.core.chain;

/**
 * 发送责任链节点。每个节点完成一类横切校验或动作，通过 {@link #next()} 串联。
 */
public abstract class SendHandler {

    private SendHandler next;

    /**
     * 设置后继节点并返回该节点，便于链式装配。
     */
    public SendHandler next(SendHandler next) {
        this.next = next;
        return next;
    }

    public SendHandler getNext() {
        return next;
    }

    /**
     * 处理当前节点；校验不通过时应抛出业务异常终止整条链。
     */
    public void handle(SendContext context) {
        doHandle(context);
    }

    /**
     * 调用后继节点，链路末尾自动结束。
     */
    protected void proceed(SendContext context) {
        if (next != null) {
            next.handle(context);
        }
    }

    protected abstract void doHandle(SendContext context);
}
