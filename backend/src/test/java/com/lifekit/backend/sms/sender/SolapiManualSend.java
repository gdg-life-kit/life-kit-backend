package com.lifekit.backend.sms.sender;

import com.lifekit.backend.sms.entity.SmsMessage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

// IntelliJ에서 main을 직접 실행할 때만 사용한다. Spring, DB, 예약 발송기는 시작하지 않는다.
public final class SolapiManualSend {

    private static final String TEXT = """
            [Life Kit]
            비상 인계 문자 발송 연동 테스트입니다.
            이 문자를 받으셨다면 테스트가 완료되었습니다.""";

    private SolapiManualSend() {}

    public static void main(String[] args) {
        var env = System.getenv();
        String phone = env.getOrDefault("SOLAPI_SENDER_NUMBER", "");
        if (!phone.matches("010[0-9]{8}")) {
            System.out.println("발송 취소. SOLAPI_SENDER_NUMBER에 본인 휴대전화 번호 11자리를 입력하세요.");
            return;
        }
        try (var client = new SolapiClient(URI.create("https://api.solapi.com"),
                env.getOrDefault("SOLAPI_API_KEY", ""), env.getOrDefault("SOLAPI_API_SECRET", ""),
                Duration.ofSeconds(8))) {
            System.out.println("등록한 발신번호로 유료 LMS 1건을 보냅니다. 본인 번호가 맞으면 SEND 1을 입력하세요.");
            System.out.println(run(client, phone, new BufferedReader(new InputStreamReader(System.in))));
        } catch (IllegalArgumentException invalid) {
            System.out.println("SOLAPI_API_KEY와 SOLAPI_API_SECRET 설정을 확인하세요.");
        } catch (IOException unreadable) {
            System.out.println("확인 입력을 읽을 수 없어 발송을 취소했습니다.");
        }
    }

    static String run(SolapiClient client, String phone, BufferedReader input) throws IOException {
        if (!"SEND 1".equals(input.readLine())) {
            return "발송을 취소했습니다.";
        }

        // 업무 데이터는 저장하지 않는다. 시도 ID 0으로 실제 DB의 양수 ID와 구분한다.
        var now = LocalDateTime.now(ZoneOffset.UTC);
        var message = new SmsMessage(1, phone, now);
        message.claim(now);
        var result = client.send(new SmsSender.Attempt(0, 1), message, phone, TEXT);
        return switch (result) {
            case SmsSender.Accepted accepted -> "SOLAPI 접수 성공. 휴대전화 수신 여부를 확인하세요.";
            case SmsSender.Rejected rejected -> switch (rejected.reason()) {
                case UNKNOWN -> "접수 여부 미확정. 재실행하지 말고 SOLAPI 발송 내역을 확인하세요.";
                case TEMPORARY -> "일시적 요청 제한. 자동 재시도하지 않습니다.";
                case PERMANENT -> "접수 거절. SOLAPI 권한, 허용 IP, 발신번호 및 잔액을 확인하세요.";
            };
        };
    }
}
