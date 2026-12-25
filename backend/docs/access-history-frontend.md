# 마이페이지 개인정보 열람 기록 연동

대상은 임시 통합 PR #78의 Swagger 0.4.0 확장 API입니다. Swagger UI에서 **열람 기록 → 내 공유 정보 열람 기록 조회**를 찾으세요. 작업 ID는 `myAccessHistory`입니다.

## 화면 연결

1. 마이페이지의 **개인 정보 및 보안** 메뉴에 이동 동작을 추가합니다. 프론트 경로는 `/mypage/access-logs`를 제안합니다.
2. 진입하면 기존 회원 인증 클라이언트로 첫 페이지를 조회합니다. 서버의 회원 JWT로 본인을 식별하므로 사용자 ID, 대리인 ID, 문자 링크 토큰을 보내지 않습니다.
3. 업무 제목, 인계 당시 지정 담당자, 한국 시간, 조회 결과를 서버 순서대로 표시합니다. 결과 문구는 **조회 성공**과 **조회 실패**를 권장합니다.
4. 첫 페이지가 비어 있으면 “아직 공유 정보 열람 기록이 없어요.”를 표시합니다. 다음 페이지가 비었을 때는 이미 표시한 목록을 유지합니다.

## 요청과 응답

`GET /api/v1/me/access-logs?page=0&size=20` · 회원 Bearer 인증

기존 클라이언트의 기본 주소가 `/api/v1`까지 포함하면 아래와 같이 상대 경로만 사용합니다. `api`는 기존 Axios 인스턴스를 가리키는 예시 이름입니다.

```ts
type AccessHistoryItem = {
  handoverId: string
  requestId: string
  title: string
  assigneeName: string
  accessedAt: string
  success: boolean
}

type AccessHistory = { items: AccessHistoryItem[]; hasNext: boolean }

async function getAccessHistory(page = 0, size = 20, signal?: AbortSignal) {
  const response = await api.get<AccessHistory>('/me/access-logs', {
    params: { page, size }, signal,
  })
  return response.data
}
```

응답 본문 최상위에 `items`와 `hasNext`가 있습니다. 응답 본문을 바로 돌려주는 공통 함수라면 `.data`를 한 번 더 읽지 않습니다.

```json
{
  "items": [{
    "handoverId": "ho_example",
    "requestId": "req_example",
    "title": "화분 관리",
    "assigneeName": "예시 담당자",
    "accessedAt": "2026-12-25T01:00:00+09:00",
    "success": true
  }],
  "hasNext": false
}
```

## 목록과 개인정보 처리

- `page`는 0부터, `size`는 1~50이며 기본값은 20입니다. 총 건수는 제공하지 않습니다. `hasNext`가 참일 때만 더 보기를 표시합니다. 요청 중 중복 클릭을 막고 성공 후에만 페이지를 증가시킵니다.
- 진행 중이거나 종료된 **본인 소유 인계**가 대상입니다. 대리인으로 시작한 다른 회원의 인계 기록은 보이지 않습니다.
- `assigneeName`은 지정된 담당자입니다. 실제로 누가 화면을 봤는지는 확인할 수 없습니다. `success`는 서버가 공유 정보를 조회한 결과입니다. 문자 발송 상태나 업무의 성공 여부와 구분하세요.
- 상세 열람, 메모 저장, 완료 처리 등 공유 정보를 다시 반환할 때마다 기록이 남을 수 있습니다. 같은 업무와 시각에 여러 기록이 생길 수 있으므로 `requestId`나 시각만으로 중복을 제거하지 않습니다. 행 키는 응답 페이지 번호와 페이지 내 순번을 함께 사용할 수 있습니다.
- 서버는 최신순으로 반환합니다. 새 기록이 추가되면 페이지 경계가 달라질 수 있어 새로고침 때는 첫 페이지부터 교체합니다. 시간 표시는 `Intl.DateTimeFormat`의 `timeZone: 'Asia/Seoul'`을 사용하세요.
- 응답에는 `Cache-Control: no-store`가 적용됩니다. 기록이나 인증 정보를 브라우저 영구 저장소와 분석 로그에 남기지 않습니다. 로그아웃·계정 전환 시 진행 중인 요청을 취소하고 이전 회원의 목록과 쿼리 캐시를 비웁니다.

## 오류 처리와 인수 확인

| 상황 | 확인할 동작 |
| --- | --- |
| 200, 결과 없음 | 빈 화면 안내, 더 보기 숨김 |
| 200, 항목의 success가 false | 조회 실패 행으로 표시하고 다른 행은 그대로 유지 |
| 400 INVALID_INPUT | 페이지 범위와 자료형 확인, 같은 요청 자동 반복 금지 |
| 401 AUTH_REQUIRED | 기존 기록 제거 후 재로그인 안내 |
| 500 INTERNAL_ERROR | 화면에 다시 시도 버튼 표시, 민감 정보 노출 금지 |

시연 계정에서 `size=1`로 첫 페이지와 다음 페이지를 확인한 뒤 기본값으로 복원하세요. 다른 회원으로 전환했을 때 이전 목록이 순간적으로도 보이지 않는지 확인합니다. 기록 목록을 읽는 것만으로 새 열람 기록이 생기지 않아야 합니다.

## 독립 브랜치에서 검증

#44 단독 빌드는 테스트 인증 주체로 소유자 범위와 페이지 경계를 확인합니다. 실제 로그인과 세션 회수는 아래 선택 테스트로 확인합니다. #69의 로그인 및 CORS 설정과 #73의 회원 인증 필터, #44의 조회 코드를 테스트 클래스 경로에서 조합합니다. 임시 MySQL 컨테이너와 테스트용 참조 테이블을 사용하므로 Docker가 필요합니다.

#69의 backend 폴더에서 두 경로를 각 작업 공간에 맞춰 실행하세요.

```powershell
$accessBackend = (Resolve-Path '../../life-kit-backend-access-log-44/backend').Path
$securityBackend = (Resolve-Path '../../life-kit-backend-security-73/backend').Path
.\gradlew.bat -I "$accessBackend/src/accessHistoryTest/history.gradle" "-PsecurityBackend=$securityBackend" accessHistoryBrowserTest
```

MockMvc로 배포·로컬 프론트 출처의 사전 요청과 마지막 페이지 이후의 빈 목록, 로그아웃한 JWT 재사용 차단을 검사합니다. 실제 브라우저와 정식 통합 스키마에서의 검증은 별도로 진행합니다.
