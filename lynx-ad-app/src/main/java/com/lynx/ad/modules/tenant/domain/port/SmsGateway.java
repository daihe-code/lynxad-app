package com.lynx.ad.modules.tenant.domain.port;

import com.lynx.ad.common.domain.PhoneNumber;

public interface SmsGateway {

    void send(PhoneNumber phone, String code);

    default void sendClosure(PhoneNumber phone,String code) {
        throw new com.lynx.ad.common.exception.BizException(1114,"账号注销短信未配置");
    }

    record Invitation(String team, String role, String operator) {}
    default void sendTeamJoin(PhoneNumber phone, String code, Invitation invitation) {
        throw new com.lynx.ad.common.exception.BizException(1114,"团队加入短信未配置");
    }
}
