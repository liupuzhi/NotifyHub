package com.notifyhub.core.admin.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdminLoginResp {

    private String token;
    private String username;
    private long expiresAtEpochSeconds;
    private long expiresInSeconds;
}
