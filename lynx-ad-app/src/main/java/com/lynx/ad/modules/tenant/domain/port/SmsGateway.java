package com.lynx.ad.modules.tenant.domain.port;

import com.lynx.ad.common.domain.PhoneNumber;

public interface SmsGateway {

    void send(PhoneNumber phone, String code);

    default void sendTeamJoin(PhoneNumber phone, String code, String team, String role, String operator) {
        throw new com.lynx.ad.common.exception.BizException(1114,"团队加入短信未配置");
    }
}
