package com.lynx.ad.modules.tenant.infrastructure.sms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.aliyun.dysmsapi20170525.models.SendSmsResponse;
import com.aliyun.dysmsapi20170525.models.SendSmsResponseBody;
import com.aliyun.tea.TeaException;
import com.lynx.ad.common.config.LynxAdProperties;
import com.lynx.ad.common.domain.PhoneNumber;
import com.lynx.ad.common.exception.BizException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LiveSmsGatewayTest {

    private static final PhoneNumber PHONE = new PhoneNumber("13900002003");

    @Test
    void sendsApprovedTemplateAndSixDigitCode() {
        var properties = configured();
        var calls = new AtomicInteger();
        var gateway = new LiveSmsGateway(properties, request -> {
            calls.incrementAndGet();
            assertEquals(PHONE.value(), request.getPhoneNumbers());
            assertEquals("灵投", request.getSignName());
            assertEquals("SMS_338901310", request.getTemplateCode());
            assertEquals("{\"code\":\"123456\"}", request.getTemplateParam());
            return response("OK");
        });

        gateway.send(PHONE, "123456");
        assertEquals(1, calls.get());
    }

    @Test
    void teamJoinAndClosureUseLoginTemplateWithOnlyTheCode() {
        var calls = new AtomicInteger();
        var gateway = new LiveSmsGateway(configured(), request -> {
            assertEquals(PHONE.value(), request.getPhoneNumbers());
            assertEquals("灵投", request.getSignName());
            assertEquals("SMS_338901310", request.getTemplateCode());
            String expectedCode = calls.getAndIncrement() == 0 ? "056031" : "003187";
            assertEquals("{\"code\":\"" + expectedCode + "\"}", request.getTemplateParam());
            return response("OK");
        });

        gateway.sendTeamJoin(PHONE, "056031");
        gateway.sendClosure(PHONE, "003187");
        assertEquals(2, calls.get());
    }

    @Test
    void rejectsInvalidCodesAndMissingSharedTemplateBeforeSending() {
        var properties = configured();
        var gateway = new LiveSmsGateway(properties, request -> {
            throw new AssertionError("should not call provider");
        });
        assertEquals(1113, assertThrows(BizException.class, () -> gateway.send(PHONE, null)).code());
        assertEquals(1113, assertThrows(BizException.class, () -> gateway.sendTeamJoin(PHONE, "12345")).code());
        assertEquals(1113, assertThrows(BizException.class, () -> gateway.sendClosure(PHONE, "12345a")).code());

        properties.getSms().getLive().setTemplateCode("EMPTY");
        assertEquals(1114, assertThrows(BizException.class, () -> gateway.send(PHONE, "123456")).code());
        assertEquals(1114, assertThrows(BizException.class, () -> gateway.sendTeamJoin(PHONE, "056031")).code());
        assertEquals(1114, assertThrows(BizException.class, () -> gateway.sendClosure(PHONE, "003187")).code());
    }

    @Test
    void rejectsProviderFailureWithoutExposingProviderDetails() {
        var gateway = new LiveSmsGateway(configured(), request -> response("isv.SMS_SIGNATURE_ILLEGAL"));
        BizException error = assertThrows(BizException.class, () -> gateway.send(PHONE, "123456"));
        assertEquals(1113, error.code());
        assertEquals("短信服务配置异常，验证码发送失败", error.getMessage());
    }

    @ParameterizedTest
    @CsvSource({
        "isv.MOBILE_NUMBER_ILLEGAL,1001,手机号错误，验证码发送失败",
        "isv.BUSINESS_LIMIT_CONTROL,1115,验证码发送过于频繁，请稍后再试",
        "isv.SIGN_STATE_ILLEGAL,1113,短信服务配置异常，验证码发送失败",
        "isv.SMS_SIGNATURE_SCENE_ILLEGAL,1113,短信服务配置异常，验证码发送失败",
        "isv.SMS_TEMPLATE_ILLEGAL,1113,短信服务配置异常，验证码发送失败",
        "isv.AMOUNT_NOT_ENOUGH,1113,短信服务暂不可用，验证码发送失败",
        "isv.OUT_OF_SERVICE,1113,短信服务暂不可用，验证码发送失败",
        "isp.SYSTEM_ERROR,1113,验证码发送失败，请稍后重试",
        "unknown,1113,验证码发送失败，请稍后重试"
    })
    void givesTheActualFailureReasonForBothResponseAndSdkException(String providerCode, int code, String message) {
        for (boolean sdkException : new boolean[]{false, true}) {
            var gateway = new LiveSmsGateway(configured(), request -> {
                if (sdkException) {
                    var failure = new TeaException();
                    failure.setCode(providerCode);
                    failure.setMessage("provider request contains sensitive values");
                    throw failure;
                }
                return response(providerCode);
            });
            BizException error = assertThrows(BizException.class, () -> gateway.send(PHONE, "123456"));
            assertEquals(code, error.code());
            assertEquals(message, error.getMessage());
        }
    }

    @Test
    void missingProviderResponseDoesNotBlameThePhoneNumber() {
        for (var response : new SendSmsResponse[]{null, new SendSmsResponse(), response(null)}) {
            var gateway = new LiveSmsGateway(configured(), request -> response);
            BizException error = assertThrows(BizException.class, () -> gateway.send(PHONE, "123456"));
            assertEquals(1113, error.code());
            assertEquals("验证码发送失败，请稍后重试", error.getMessage());
        }
    }

    @Test
    void rejectsTransportFailureWithoutSavingAnOtp() {
        var gateway = new LiveSmsGateway(configured(), request -> {
            throw new IllegalStateException("provider request contains sensitive values");
        });
        BizException error = assertThrows(BizException.class, () -> gateway.send(PHONE, "123456"));
        assertEquals(1113, error.code());
    }

    @Test
    void refusesPlaceholderSignOrUnknownVendor() {
        var properties = configured();
        properties.getSms().getLive().setSignName("EMPTY");
        var gateway = new LiveSmsGateway(properties, request -> {
            throw new AssertionError("should not call provider");
        });
        assertEquals(1114, assertThrows(BizException.class, () -> gateway.send(PHONE, "123456")).code());

        properties.getSms().getLive().setSignName("灵投");
        properties.getSms().getLive().setVendor("unknown");
        assertEquals(1114, assertThrows(BizException.class, () -> gateway.send(PHONE, "123456")).code());
    }

    private static LynxAdProperties configured() {
        var properties = new LynxAdProperties();
        var live = properties.getSms().getLive();
        live.setVendor("aliyun");
        live.setEndpoint("dysmsapi.aliyuncs.com");
        live.setAccessKey("test-key");
        live.setAccessSecret("test-secret");
        live.setSignName("灵投");
        live.setTemplateCode("SMS_338901310");
        return properties;
    }

    private static SendSmsResponse response(String code) {
        return new SendSmsResponse().setBody(new SendSmsResponseBody().setCode(code));
    }
}
