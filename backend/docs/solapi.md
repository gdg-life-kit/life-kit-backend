# SOLAPI 업무 요청 문자 시연

업무 한 건을 LMS 한 통으로 발송한다. 같은 담당자에게 두 건을 배정하면 두 통이 과금될 수 있다.
발송과 접수 확인은 기본적으로 꺼져 있다. 자동 테스트는 외부로 발송하지 않는다.

## 인증번호 SMS 연동

인증번호는 업무 LMS와 별도로 기본 비활성이다. 실제 발송에는 solapi 프로필, SMS 권한, 접수 확인 클라이언트 설정 및 별도 `LIFEKIT_SMS_OTP_ENABLED=true`가 모두 필요하다. local 또는 test 프로필이 함께 있으면 실제 발송기를 등록하지 않는다. 업무 발송만 활성화해도 인증 문자는 발송되지 않는다.

업무 문자와 같은 수신 허용 목록을 사용하며 비워 두면 발신번호 본인에게만 허용한다. 여섯 자리 숫자만 요청하고 접수 여부가 불확실하면 자동 재시도하지 않는다. 공급자 접수는 단말기 수신을 보장하지 않는다.

회원 인증 API는 local 이외의 환경에서는 `VerificationSmsSender.Live`가 등록되어야 인증번호 요청과 검증을 허용한다. 고정 인증번호는 기존과 같이 local 단독 프로필과 루프백 바인딩에서만 허용한다.

`POST /api/v1/auth/challenges`는 대상 번호에 한해 DB 커밋 후 한 번 발송한다. 공급자 오류로 503을 반환해도 이미 요청 기록이 저장되어 있으므로 60초 내 재요청은 429로 차단된다. 번호와 목적별로 첫 요청부터 한 시간에 5회까지 허용한다. 두 제한이 겹치면 더 늦은 시각까지 기다린다.

프론트는 429 또는 503 응답의 `Retry-After` 헤더를 초 단위로 읽고, 그동안 재요청 버튼을 비활성화한다. 자동 재발송은 하지 않는다. 예를 들어 첫 요청 후 4분에 다섯 번째 문자를 요청하면 다음 요청까지 3,360초가 남는다.

비밀번호 재설정(`PASSWORD_RESET`)은 활성 일반 회원의 기존 번호로 발송한다. 미가입·비밀번호 미설정 등 대상이 없는 경우에도 202와 동일한 재요청 제한을 적용하고 발송기는 호출하지 않는다. 전화번호 변경(`PHONE_CHANGE`)은 회원 JWT가 필요하며 새 번호가 수신 허용 목록에 있어야 한다.

`SolapiOtpIntegrationTest`는 일회용 MySQL 8.4와 루프백 HTTP 서버를 사용한다. 가입·비밀번호 재설정·번호 변경과 기존 JWT 무효화, 공급자 장애 및 재발송 제한을 검증한다. 실발송 키는 필요하지 않다.

## 실발송 없는 통합 테스트

JDK 25와 Docker를 준비하고 `backend`에서 실행한다. 실발송 설정과 인증 정보는 전달하지 않는다.
기본 빌드는 정식 Flyway 마이그레이션만 사용한다. V12와 V13을 별도 SQL로 중복 적용하지 않는다.

인계 시작·종료와 링크 조회까지 검증하려면 아래 속성에 각 브랜치의 `backend` 폴더를 지정한다.
main에 반영된 #29의 토큰 회수와 #73의 필터 체인을 사용하며 업무 요청은 로컬 모의 발송기를 사용한다.

```powershell
.\gradlew.bat test -I gradle/start-integration.gradle `
    "-PstartBackend=<#64 경로>" "-PkeysBackend=<#40 경로>" "-PendBackend=<#60 경로>" `
    "-PpreviewBackend=<#52 경로>" "-PrateBackend=<#46 경로>" `
    --tests '*SmsIntegrationTest' --tests '*SmsPreviewIntegrationTest'
```

#42의 만료 처리와 #60의 종료 서비스 및 관련 의존성이 포함된 별도 통합 사본에서
`./gradlew -I src/smsConcurrencyTest/concurrency.gradle smsConcurrencyTest`로 발송 중 종료와 만료를 검증한다.
#27의 알림 처리기가 포함되면 `SmsMessageServiceTest`에서 최종 실패 알림의 저장 결과도 확인한다.

## 수동으로 본인에게 LMS 한 건 보내기

1. #32 작업 공간의 backend를 IntelliJ에서 열고 Gradle 동기화를 마친다.
2. Run → Edit Configurations → + → Application에서 JDK 25와 테스트 모듈(보통 backend.test)을 선택한다.
   Main class는 `com.lifekit.backend.sms.sender.SolapiManualSend`로 지정한다.
3. 이 실행 구성의 Environment variables에 SOLAPI_API_KEY, SOLAPI_API_SECRET, SOLAPI_SENDER_NUMBER를 입력한다.
   발신번호가 본인 번호인지 확인하고 실행 구성은 공유하지 않는다.
4. 실행 후 콘솔에 `SEND 1`을 입력하고 Enter를 누르면 해당 발신번호로 과금 가능한 LMS 한 건을 요청한다.
   다른 입력이나 빈 줄은 취소다. 실행할 때마다 새 요청이 가능하므로 접수 미확정 시 재실행하지 않는다.
5. 휴대전화와 SOLAPI 발송 내역에서 결과를 확인한다. 본문에는 링크나 업무 정보가 없다.

수동 클래스는 Spring을 시작하지 않고 발송 API를 직접 호출한다.
LIFEKIT_SMS_ENABLED가 false여도 콘솔에서 확인하면 발송된다. 예약 발송, 접수 조회, 자동 재시도는 실행하지 않는다.

## Spring Boot 예약 발송용 IntelliJ 실행 구성

개인 실행 구성에만 입력한다. 키, 전화번호, 인증 헤더, 문자 본문 및 토큰을 공유 설정이나 로그에 남기지 않는다.

| 환경변수 | 설정 |
| --- | --- |
| SPRING_PROFILES_ACTIVE | solapi 단독 사용. local 또는 test와 함께 쓰지 않는다. |
| SOLAPI_API_KEY / SOLAPI_API_SECRET | 허용 IP와 LMS 발송 및 메시지 조회 권한을 확인한 키와 시크릿 |
| SOLAPI_SENDER_NUMBER | 등록한 010 휴대전화 번호 11자리, 기호 제외 |
| SOLAPI_ALLOWED_RECIPIENTS | 생략하면 발신번호로만 전송. 지정하면 쉼표로 구분한 목록으로 대체한다. |
| LIFEKIT_SMS_CONFIRMATION_ENABLED | true로 설정하면 기존 미확정 건을 외부 조회할 수 있다. |
| LIFEKIT_SMS_ENABLED | 준비 중에는 false. 접수 확인을 활성화하고 실제 과금에 동의한 시점에만 true로 재시작한다. |
| LIFEKIT_SMS_FRONTEND_ORIGIN | 기본값은 https://life-kit-front.vercel.app 이며 경로 없이 HTTPS 출처만 지정한다. |

## 시연 전 확인

1. 비상 인계 시작, 문자 예약, 토큰 발급 및 검증 기능과 해당 스키마를 갖춘 별도 시연 환경을 사용한다.
   프론트의 /guest/request 화면이 발급 서버와 같은 DB를 사용하는 API에 연결되는지 확인한다.
   휴대폰의 localhost는 개발 노트북에 연결되지 않는다.
2. 시연 DB에서 아래 건수를 확인한다. 기존 대기 건은 실행 직후 처리될 수 있고 허용 목록 밖의 건은 영구 실패 처리된다.
   건수가 0이 아니면 발송을 켜기 전에 대기 사유와 대상을 확인한다.

   ```sql
   SELECT COUNT(*) FROM sms_messages WHERE status = 'QUEUED';
   ```

3. 실제 발송 시에는 본인 번호로 업무 한 건만 예약해 접수, 단말 수신, 링크 접근을 각각 확인한다.
   시연이 끝나면 발송을 끄고 재시작한다. 미확정 건이 남으면 접수 확인만 유지할 수 있다.

## 중복 발송 방지

- [발송 API](https://solapi.com/developers/api/messages)에서 한 건의 접수가 확인되면 그룹 ID를 저장한다.
  SENT는 공급자 접수를 의미한다. 이후 통신사 최종 배달 결과는 추적하지 않는다.
- HTTP 429는 기존 재시도 정책을 적용한다. 인증 오류나 명시적인 등록 실패는 영구 실패로 처리한다.
- 응답 유실, 서버 오류 등은 미확정으로 두고 재발송하지 않는다.
  [메시지 조회](https://solapi.com/developers/api/msg-getList)에서 시도 시각 전후 5분의 LMS를 최대 500건 확인한다.
  시도 식별자, 수신번호, 유형이 일치하고 상태 코드가 3000 또는 4000일 때만 접수를 확정한다.
  조회 범위를 넘거나 상태를 확정하지 못하면 SOLAPI 콘솔에서 직접 확인한다. 중복 예약하지 않는다.
