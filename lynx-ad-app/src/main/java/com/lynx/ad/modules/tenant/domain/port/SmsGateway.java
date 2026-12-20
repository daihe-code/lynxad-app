package com.lynx.ad.modules.tenant.domain.port;

import com.lynx.ad.common.domain.PhoneNumber;

public interface SmsGateway {

    void send(PhoneNumber phone, String code);

    // 仅复用发送模板，验证码的签发和核验由各业务独立处理。
    default void sendClosure(PhoneNumber phone, String code) {
        send(phone, code);
    }

    default void sendTeamJoin(PhoneNumber phone, String code) {
        send(phone, code);
    }
}
