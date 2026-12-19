package com.notifyhub.core.admin;

import com.notifyhub.core.admin.auth.AdminJwtService;
import com.notifyhub.core.common.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@TestPropertySource(properties = "notify.chaos-lab.enabled=false")
class AdminChaosDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AdminJwtService adminJwtService;

    @Test
    void shouldRejectChaosProxyWithForbiddenWhenSwitchDisabled() throws Exception {
        String authHeader = "Bearer " + adminJwtService.issueToken("admin").token();

        mockMvc.perform(get("/api/v1/admin/capabilities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.chaosLabEnabled").value(false));

        mockMvc.perform(get("/api/v1/admin/chaos/vendors")
                        .header("Authorization", authHeader))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN.getCode()));

        mockMvc.perform(post("/api/v1/admin/chaos/idempotency/reset")
                        .header("Authorization", authHeader))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.FORBIDDEN.getCode()));
    }
}
