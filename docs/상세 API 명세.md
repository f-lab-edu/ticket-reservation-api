# 티켓팅 서비스 상세 API 명세

> [API 목록](API%20목록.md)의 API별 요청·응답 형식과 오류 응답을 정의합니다.
> 기능별 동작 규칙은 [기능정의서](기능정의서.md)를 따르며, 해당 항목 번호를 표기합니다.
> API는 구현 시점에 이 문서에 추가합니다.

## 1. 공통 규칙

- Base path: `/api/v1`
- 요청·응답 본문은 JSON을 사용합니다.
- 요청 본문의 `integer` 필드에 소수점이 있는 숫자(예: `1.5`, `1.0`)를 보내면 `400`으로 거절합니다.

### 1.1. 오류 응답

오류 응답은 [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) ProblemDetail 형식(`application/problem+json`)을 사용합니다.

| 필드 | 설명 |
|---|---|
| `type` | 항상 `about:blank` |
| `title` | HTTP 상태 이름 (예: `Conflict`) |
| `status` | HTTP 상태 코드 |
| `detail` | 오류 설명 |
| `instance` | 요청 경로 |
| `code` | 오류 코드 (1.2). 1.2의 오류 코드에 해당할 때만 포함됩니다. |
| (추가 필드) | 다시 요청하는 데 필요한 값입니다. 1.2 표의 `추가 필드` 열에 적힌 오류 코드에만 포함되며, 그 밖의 오류 응답에는 포함되지 않습니다. |

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "이미 사용 중인 이메일입니다.",
  "instance": "/api/v1/members",
  "code": "DUPLICATE_EMAIL"
}
```

### 1.2. 오류 코드

| code | status | detail | 추가 필드 |
|---|---|---|---|
| `DUPLICATE_EMAIL` | 409 | 이미 사용 중인 이메일입니다. | - |
| `INVALID_CREDENTIALS` | 401 | 이메일 또는 비밀번호가 올바르지 않습니다. | - |
| `UNAUTHORIZED` | 401 | 인증 정보가 없거나 유효하지 않습니다. | - |
| `INVALID_REFRESH_TOKEN` | 401 | 리프레시 토큰이 유효하지 않습니다. | - |
| `FORBIDDEN` | 403 | 요청한 작업을 수행할 권한이 없습니다. | - |
| `AUTH_STORE_UNAVAILABLE` | 503 | 인증 서비스를 일시적으로 사용할 수 없습니다. | - |
| `INVALID_SALE_START_AT` | 400 | 판매 시작 일시는 현재 시각보다 늦어야 합니다. | - |
| `INVALID_SALE_PERIOD` | 400 | 판매 종료 일시는 판매 시작 일시보다 늦어야 합니다. | - |
| `SALE_END_AFTER_PERFORMANCE` | 400 | 판매 종료 일시는 공연 일시보다 빨라야 합니다. | - |
| `INVALID_SALE_END_AT` | 400 | 판매 종료 일시는 현재 시각보다 늦어야 합니다. | - |
| `INVALID_PERFORMANCE_AT` | 400 | 공연 일시는 현재 시각보다 늦어야 합니다. | - |
| `PERFORMANCE_NOT_FOUND` | 404 | 공연을 찾을 수 없습니다. | - |
| `SCHEDULE_CHANGE_NOT_ALLOWED` | 409 | 예약이 있는 공연은 공연 일시와 판매 시작 일시를 변경할 수 없습니다. | - |
| `PERFORMANCE_ALREADY_STARTED` | 409 | 공연 일시가 지난 공연은 수정할 수 없습니다. | - |
| `TOTAL_QUANTITY_BELOW_RESERVED` | 409 | 총 판매 수량은 예약된 수량보다 적을 수 없습니다. | `reservedQuantity` (integer): 처리 시점의 예약 수량 |
| `PERFORMANCE_MODIFIED` | 412 | 공연 정보가 변경되었습니다. 최신 정보를 다시 조회한 뒤 수정해 주세요. | - |
| `IF_MATCH_REQUIRED` | 428 | If-Match 헤더에 조회 시 받은 ETag 하나를 포함해야 합니다. | - |
| `STOCK_BUSY` | 503 | 요청이 많아 처리하지 못했습니다. 잠시 후 다시 시도해 주세요. | - |
| `NOT_ON_SALE` | 409 | 판매 기간이 아닌 공연입니다. | - |
| `INSUFFICIENT_STOCK` | 409 | 잔여 판매 수량이 부족합니다. | `remainingQuantity` (integer): 처리 시점에 확보할 수 있었던 잔여 판매 수량. 동시에 처리 중인 다른 예약이 확보한 수량은 제외 |
| `RESERVATION_NOT_FOUND` | 404 | 예약을 찾을 수 없습니다. | - |
| `CANCELLATION_PERIOD_ENDED` | 409 | 공연 일시가 지나 예약을 취소할 수 없습니다. | - |
| `RESERVATION_NOT_CANCELABLE` | 409 | 결제 대기 또는 예약 확정 상태의 예약만 취소할 수 있습니다. | - |
| `PAYMENT_IN_PROGRESS` | 409 | 결제가 진행 중인 예약입니다. 결제 결과를 확인한 후 다시 시도해 주세요. | - |
| `RESERVATION_NOT_PAYABLE` | 409 | 결제 대기 상태의 예약만 결제할 수 있습니다. | - |
| `PAYMENT_DEADLINE_PASSED` | 409 | 결제 제한 시각이 지난 예약입니다. | - |
| `PAYMENT_FAILED` | 402 | 결제에 실패했습니다. | `failureReason` (string): PG사가 알려준 실패 사유 |
| `PAYMENT_RESULT_UNKNOWN` | 503 | 결제 결과를 확인하지 못했습니다. 결제 결과가 확인될 때까지 예약은 결제 중으로 유지됩니다. | - |
| `PAYMENT_CANCELED` | 409 | 공연 시작 후 10분이 지나 입장할 수 없어 결제를 취소했습니다. | - |

### 1.3. 인증

인증이 필요한 API는 로그인 또는 토큰 재발급(3.2)으로 받은 액세스 토큰을 `Authorization` 헤더에 담아 호출합니다. 액세스 토큰이 만료되면 토큰 재발급으로 새 토큰을 받습니다.

```
Authorization: Bearer {accessToken}
```

- 인증에 실패하면 [RFC 6750](https://www.rfc-editor.org/rfc/rfc6750)에 따라 `WWW-Authenticate` 헤더를 함께 반환합니다. 헤더에는 실패 원인(`error_description`)과 참고 링크(`error_uri`)가 포함될 수 있으며, 본문의 `detail`은 실패 원인과 관계없이 고정 문구입니다.

| 상황 | status | code | `WWW-Authenticate` |
|---|---|---|---|
| Bearer 토큰을 보내지 않음 (`Authorization` 헤더가 없거나 Basic 등 다른 인증 방식) | 401 | `UNAUTHORIZED` | `Bearer` |
| 액세스 토큰이 만료됐거나, 무효화됐거나, 서명·형식이 올바르지 않음 | 401 | `UNAUTHORIZED` | `Bearer error="invalid_token", error_description="...", error_uri="..."` |
| 인증은 됐지만 API에 필요한 권한이 없음 (예: 관리자 API를 일반 회원이 요청) | 403 | `FORBIDDEN` | 없음 |
| 로그인 세션 무효화 여부를 확인할 수 없음 (토큰 저장소 장애) | 503 | `AUTH_STORE_UNAVAILABLE` | 없음 |

- 인증이 필요한 API는 모두 위 표의 오류를 반환할 수 있습니다. API별 오류 표에는 이 오류를 반복해 적지 않고, 해당 API에서만 발생하는 오류만 적습니다.
- 위 표의 오류는 요청값 형식 오류를 포함한 API별 오류보다 먼저 판정합니다. 인증은 요청 본문을 읽기 전에 확인하기 때문입니다.
- 액세스 토큰 만료는 60초의 기본 허용 오차를 두고 판정합니다. 만료 시각(`exp`)이 지난 뒤 60초 이내의 토큰은 아직 유효한 것으로 처리합니다.
- 인증이 필요 없는 API는 `Authorization` 헤더를 확인하지 않습니다. 만료된 토큰을 붙여 호출해도 거절되지 않습니다.

## 2. 회원

### 2.1. 이메일 중복 확인

`GET /api/v1/members/email-availability` · 인증 불필요 · 기능정의서 4.1

#### 요청

| 위치 | 이름 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| Query | `email` | string | O | 확인할 이메일 (형식: 4.1.1) |

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `available` | boolean | 가입 가능하면 `true`, 이미 사용 중이면 `false` |

```json
{ "available": true }
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `email`이 없거나 비어 있거나 형식이 올바르지 않음 |

### 2.2. 회원 가입

`POST /api/v1/members` · 인증 불필요 · 기능정의서 4.2

#### 요청

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `email` | string | O | 이메일 (형식: 4.1.1) |
| `password` | string | O | 비밀번호 (UTF-8 기준 72바이트 이하, 4.2.1.1.1) |

```json
{
  "email": "user@example.com",
  "password": "password"
}
```

#### 응답: `201 Created`

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 회원 식별자 |
| `email` | string | 정규화된 이메일 (4.1.2) |
| `role` | string | 회원 권한 (`USER`) |

```json
{
  "id": 1,
  "email": "user@example.com",
  "role": "USER"
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `email`이 없거나 비어 있거나 형식이 올바르지 않음<br>`password`가 없거나 비어 있거나 72바이트를 초과함 |
| `DUPLICATE_EMAIL` | 409 | 이미 사용 중인 이메일 |

## 3. 인증

### 3.1. 로그인

`POST /api/v1/auth/login` · 인증 불필요 · 기능정의서 4.3.1

#### 요청

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `email` | string | O | 가입한 이메일 (가입 시와 같은 규칙으로 정규화, 4.1.2) |
| `password` | string | O | 비밀번호 (UTF-8 기준 72바이트 이하) |

```json
{
  "email": "user@example.com",
  "password": "password"
}
```

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `tokenType` | string | 항상 `Bearer` |
| `accessToken` | string | 액세스 토큰 (JWT). 회원 식별자(`sub`)와 권한(`role`)을 포함 |
| `expiresIn` | integer | 액세스 토큰 유효 시간(초), `1800` |
| `refreshToken` | string | 리프레시 토큰 (불투명 난수 문자열, 유효기간 7일) |

```json
{
  "tokenType": "Bearer",
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "expiresIn": 1800,
  "refreshToken": "q3Jx0b2m..."
}
```

#### 오류

| code | status | 상황                                                     |
|---|---|--------------------------------------------------------|
| - | 400 | `email`이 없거나 비어 있음<br>`password`가 없거나 비어 있거나 72바이트를 초과함 |
| `INVALID_CREDENTIALS` | 401 | 이메일 또는 비밀번호가 올바르지 않음 |
| `AUTH_STORE_UNAVAILABLE` | 503 | 토큰 저장소 장애 |

### 3.2. 토큰 재발급

`POST /api/v1/auth/refresh` · 인증 불필요 · 기능정의서 4.3.2

#### 요청

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `refreshToken` | string | O | 로그인 또는 이전 재발급에서 받은 리프레시 토큰 |

```json
{ "refreshToken": "q3Jx0b2m..." }
```

#### 응답: `200 OK`

로그인 응답(3.1)과 같습니다.

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `refreshToken`이 없거나 비어 있음 |
| `INVALID_REFRESH_TOKEN` | 401 | 리프레시 토큰이 존재하지 않거나, 만료됐거나, 이미 사용됐거나, 재사용 감지로 무효화됨 |
| `AUTH_STORE_UNAVAILABLE` | 503 | 토큰 저장소 장애 |

#### 비고
- 이미 사용된 리프레시 토큰으로 요청하면 탈취로 간주하며 해당 토큰이 속한 로그인 세션의 모든 액세스 토큰과 리프레시 토큰을 무효화합니다.
- 동일한 리프레시 토큰으로 동시에 재발급 요청이 발생하면 해당 로그인 세션이 무효화되어 재로그인이 필요합니다.

### 3.3. 로그아웃

`POST /api/v1/auth/logout` · 인증 필요(회원) · 기능정의서 4.3.3

#### 요청

요청 본문이 없습니다. 액세스 토큰(1.3)으로 로그인 세션을 식별합니다.

#### 응답: `204 No Content`

본문이 없습니다.

#### 오류

| code | status | 상황 |
|---|---|---|
| `AUTH_STORE_UNAVAILABLE` | 503 | 토큰 저장소 장애 |

#### 비고
- 같은 로그인 세션의 액세스 토큰과 리프레시 토큰을 모두 즉시 무효화합니다.
- 액세스 토큰이 만료됐으면 재발급(3.2) 후 로그아웃합니다.

## 4. 공연

- 일시는 한국 시간(Asia/Seoul) 기준이며, 시간대 없이 `yyyy-MM-dd'T'HH:mm:ss` 형식(ISO-8601)으로 주고받습니다. 예: `2026-12-20T19:00:00`

### 4.1. 공연 등록

`POST /api/v1/performances` · 인증 필요(관리자) · 기능정의서 4.4

#### 요청

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `title` | string | O | 공연명 (공백만으로 구성할 수 없음, 100자 이하) |
| `venue` | string | O | 공연 장소 (공백만으로 구성할 수 없음, 100자 이하) |
| `performanceAt` | string | O | 공연 일시 |
| `price` | integer | O | 티켓 가격 (0 이상, 4.4.1.2.1) |
| `totalQuantity` | integer | O | 총 판매 수량 (1 이상 100,000 이하, 4.4.1.2.2) |
| `saleStartAt` | string | O | 판매 시작 일시 (4.4.1.2.3) |
| `saleEndAt` | string | O | 판매 종료 일시 (4.4.1.2.4, 4.4.1.2.5) |

```json
{
  "title": "콘서트1",
  "venue": "장소A",
  "performanceAt": "2026-12-20T19:00:00",
  "price": 50000,
  "totalQuantity": 100,
  "saleStartAt": "2026-12-01T10:00:00",
  "saleEndAt": "2026-12-19T18:00:00"
}
```

#### 응답: `201 Created`

**헤더**

| 헤더 | 설명 |
|---|---|
| `ETag` | 공연 정보 버전을 따옴표로 감싼 값 (예: `"0"`)<br>등록 시 `"0"`이며 수정할 때마다 1씩 증가합니다(4.8.1.5).<br>공연 정보 수정(4.4) 요청의 `If-Match`에 그대로 보냅니다. |

**본문**

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 공연 식별자 |
| `title` | string | 공연명 |
| `venue` | string | 공연 장소 |
| `performanceAt` | string | 공연 일시 |
| `price` | integer | 티켓 가격 |
| `totalQuantity` | integer | 총 판매 수량 |
| `saleStartAt` | string | 판매 시작 일시 |
| `saleEndAt` | string | 판매 종료 일시 |

**예시**

```http
HTTP/1.1 201 Created
Content-Type: application/json
ETag: "0"

{
  "id": 1,
  "title": "콘서트1",
  "venue": "장소A",
  "performanceAt": "2026-12-20T19:00:00",
  "price": 50000,
  "totalQuantity": 100,
  "saleStartAt": "2026-12-01T10:00:00",
  "saleEndAt": "2026-12-19T18:00:00"
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | 요청값이 필수 여부·형식·조건을 만족하지 않음 |
| `INVALID_SALE_START_AT` | 400 | 판매 시작 일시 ≤ 현재 시각 |
| `INVALID_SALE_PERIOD` | 400 | 판매 종료 일시 ≤ 판매 시작 일시 |
| `SALE_END_AFTER_PERFORMANCE` | 400 | 판매 종료 일시 ≥ 공연 일시 |

### 4.2. 공연 상세 조회

`GET /api/v1/performances/{performanceId}` · 인증 불필요 · 기능정의서 4.7

#### 요청

| 파라미터 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `performanceId` | path | integer | O | 공연 식별자 |

#### 응답: `200 OK`

공연 등록 응답(4.1)과 같습니다. `ETag` 헤더를 포함합니다.

- 요청에 `If-None-Match`로 현재 `ETag`를 보내면 본문 없이 `304 Not Modified`를 반환합니다.

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `performanceId`가 숫자가 아님 |
| `PERFORMANCE_NOT_FOUND` | 404 | 공연이 존재하지 않음 |

### 4.3. 공연 목록 조회

`GET /api/v1/performances` · 인증 불필요 · 기능정의서 4.5, 4.6

#### 요청

| 파라미터 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `available` | query | boolean | X | `true`면 예약 가능한 공연만 조회합니다(4.5). 생략하거나 `false`면 전체 공연을 조회합니다(4.6). |

`available`은 아래 값만 허용합니다. 대소문자는 구분하지 않고, 값 앞뒤의 공백은 무시합니다.

| 입력 | 해석 |
|---|---|
| `true`, `on`, `yes`, `1` | `true` |
| `false`, `off`, `no`, `0` | `false` |
| 생략, `?available`, `?available=` | `false` |

- 예약 가능한 공연: 판매 시작 일시 ≤ 현재 시각 < 판매 종료 일시이고 잔여 판매 수량이 1 이상인 공연
- 정렬: 공연 일시 오름차순, 같으면 공연 식별자 오름차순
- 페이징 없이 조건에 맞는 공연을 모두 반환합니다.

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `performances` | array | 공연 목록. 조건에 맞는 공연이 없으면 빈 배열 |
| `performances[].id` | integer | 공연 식별자 |
| `performances[].title` | string | 공연명 |
| `performances[].venue` | string | 공연 장소 |
| `performances[].performanceAt` | string | 공연 일시 |
| `performances[].price` | integer | 티켓 가격 |
| `performances[].remainingQuantity` | integer | 잔여 판매 수량 |

```json
{
  "performances": [
    {
      "id": 1,
      "title": "콘서트1",
      "venue": "장소A",
      "performanceAt": "2026-12-20T19:00:00",
      "price": 50000,
      "remainingQuantity": 100
    }
  ]
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `available`이 요청 표에 없는 값 또는 공백만 있는 값 |

### 4.4. 공연 정보 수정

`PUT /api/v1/performances/{performanceId}` · 인증 필요(관리자) · 기능정의서 4.8

#### 요청

| 필드 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `performanceId` | path | integer | O | 공연 식별자 |
| `If-Match` | header | string | O | 수정의 기준이 된 공연 정보의 `ETag`. 공연 상세 조회(4.2) 응답의 `ETag`를 그대로 보냅니다(4.8.1.5). |

본문은 공연 등록 요청(4.1)과 같습니다. 바꾸지 않는 항목도 기존 값으로 모두 보냅니다.

```http
PUT /api/v1/performances/1
If-Match: "0"
```

- 공연 일시, 판매 시작 일시, 판매 종료 일시는 기존 값과 다를 때만 현재 시각과 비교합니다(4.8.1.2). 이미 판매가 시작된 공연도 판매 시작 일시를 그대로 보내면 수정할 수 있습니다.
- `If-Match`에는 조회할 때 받은 `ETag` 하나를 그대로 보냅니다. 수정의 기준이 된 버전 하나를 알 수 있어야 하므로, 형식에 맞는 ETag가 정확히 하나가 아니면 헤더가 없는 것과 같이 `IF_MATCH_REQUIRED`로 거절합니다.
  - 0개: 비어 있거나 형식이 맞지 않는 값 (예: 따옴표가 없는 `0`)
  - 2개 이상: 여러 ETag를 쉼표로 나열한 값
  - `*`: 리소스 존재 여부를 나타내는 와일드카드라서 거절합니다. 다른 ETag와 섞어 보내도(`"0", *`) 거절합니다.
  - 형식이 맞지 않는 값과 빈 ETag(`""`)는 무시하므로 `"0", 0`과 `"0", ""`는 `"0"` 하나로 봅니다.
- 비교는 [RFC 9110](https://www.rfc-editor.org/rfc/rfc9110#section-13.1.1)의 강한 비교를 따릅니다. 약한 ETag(`W/"0"`)는 현재 `ETag`와 일치하지 않는 것으로 봅니다.
- 현재 `ETag`와 일치하지 않으면 다른 수정이 먼저 반영된 것이므로 거절합니다. 공연을 다시 조회해 최신 정보와 `ETag`로 다시 요청합니다.
- 같은 공연에 대한 수정 요청은 하나씩 처리합니다. 같은 `ETag`로 동시에 요청하면 먼저 처리된 요청만 반영되고 나머지는 `PERFORMANCE_MODIFIED`로 거절됩니다.

#### 응답: `200 OK`

본문은 공연 등록 응답(4.1)과 같습니다.

`ETag` 헤더는 반환하지 않습니다. 이후 다시 수정하려면 공연 상세 조회(4.2)로 최신 `ETag`를 받아야 합니다.

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | 요청값이 필수 여부·형식·조건을 만족하지 않음, `performanceId`가 숫자가 아님 |
| `INVALID_SALE_START_AT` | 400 | 판매 시작 일시 ≤ 현재 시각 |
| `INVALID_SALE_PERIOD` | 400 | 판매 종료 일시 ≤ 판매 시작 일시 |
| `SALE_END_AFTER_PERFORMANCE` | 400 | 판매 종료 일시 ≥ 공연 일시 |
| `INVALID_SALE_END_AT` | 400 | 판매 종료 일시 ≤ 현재 시각 |
| `INVALID_PERFORMANCE_AT` | 400 | 공연 일시 ≤ 현재 시각 |
| `PERFORMANCE_NOT_FOUND` | 404 | 공연이 존재하지 않음 |
| `SCHEDULE_CHANGE_NOT_ALLOWED` | 409 | 예약이 있는데 공연 일시 또는 판매 시작 일시를 바꿈 |
| `PERFORMANCE_ALREADY_STARTED` | 409 | 공연이 이미 시작됨 |
| `TOTAL_QUANTITY_BELOW_RESERVED` | 409 | 총 판매 수량이 이미 예약된 수량보다 적음. 처리 시점의 예약 수량을 `reservedQuantity`로 함께 반환 (4.8.1.2.3.1) |
| `PERFORMANCE_MODIFIED` | 412 | `If-Match`가 현재 공연 정보의 `ETag`와 일치하지 않음 (다른 수정이 먼저 반영됨) |
| `IF_MATCH_REQUIRED` | 428 | `If-Match` 헤더가 없거나, `*`가 들어 있거나, 형식에 맞는 ETag가 정확히 하나가 아님 |
| `STOCK_BUSY` | 503 | 같은 공연에서 처리 중인 예약 신청·예약 취소·예약 만료 처리나 다른 관리자의 공연 정보 수정이 완료되지 않아 공연 락을 3초 안에 얻지 못했거나, 결제 처리 중인 만료 대상 예약의 락을 3초 안에 얻지 못함 |

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "총 판매 수량은 예약된 수량보다 적을 수 없습니다.",
  "instance": "/api/v1/performances/1",
  "code": "TOTAL_QUANTITY_BELOW_RESERVED",
  "reservedQuantity": 30
}
```

오류가 여러 개 해당하면 아래 우선순위가 높은(숫자가 작은) 그룹의 오류를 먼저 반환합니다.

| 우선순위 | 오류 그룹 | 오류 |
|---|---|---|
| 1 | 요청 파싱·형식 오류 | 요청값 형식 오류 (`400`, 코드 없음) |
| 2 | 요청 선결 조건 | `IF_MATCH_REQUIRED` |
| 3 | 처리 혼잡 | `STOCK_BUSY` |
| 4 | 대상 리소스 확인 | `PERFORMANCE_NOT_FOUND` |
| 5 | 동시성 충돌 | `PERFORMANCE_MODIFIED` |
| 6 | 상태 기반 업무 규칙 | `PERFORMANCE_ALREADY_STARTED` → `SCHEDULE_CHANGE_NOT_ALLOWED` |
| 7 | 날짜 값 검증 | `INVALID_SALE_PERIOD`, `INVALID_SALE_START_AT`, `INVALID_SALE_END_AT`, `INVALID_PERFORMANCE_AT`, `SALE_END_AFTER_PERFORMANCE` |
| 8 | 예약 수량에 기대는 검증 | `TOTAL_QUANTITY_BELOW_RESERVED` |

- `ETag`는 공연 정보를 수정할 때만 바뀌므로, 조회한 뒤 예약만 생겼다면 `PERFORMANCE_MODIFIED`로 거절하지 않습니다. 예약 때문에 요청을 받아들일 수 없으면 `SCHEDULE_CHANGE_NOT_ALLOWED`나 `TOTAL_QUANTITY_BELOW_RESERVED`로 거절합니다.

### 4.5. 공연 잔여 수량 조회

`GET /api/v1/performances/{performanceId}/stock` · 인증 불필요 · 기능정의서 4.7.2

#### 요청

| 파라미터 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `performanceId` | path | integer | O | 공연 식별자 |

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `performanceId` | integer | 공연 식별자 |
| `remainingQuantity` | integer | 잔여 판매 수량 (총 판매 수량 - 결제 대기·결제 중·예약 확정 상태의 예약 수량) |

```json
{
  "performanceId": 1,
  "remainingQuantity": 70
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `performanceId`가 숫자가 아님 |
| `PERFORMANCE_NOT_FOUND` | 404 | 공연이 존재하지 않음 |

## 5. 예약

- 요청의 일시 형식은 공연(4장)과 같습니다.
- 응답의 예약 일시(`reservedAt`)와 결제 제한 시각(`paymentDeadlineAt`)은 마이크로초 6자리까지 `yyyy-MM-dd'T'HH:mm:ss.SSSSSS` 형식으로 반환합니다. 예: `2026-12-05T12:00:00.123456`

### 5.1. 예약 신청

`POST /api/v1/reservations` · 인증 필요(회원, 관리자) · 기능정의서 4.9.1

#### 요청

| 필드 | 타입 | 필수 | 설명 |
|---|---|---|---|
| `performanceId` | integer | O | 예약할 공연 식별자 |
| `quantity` | integer | O | 예약 수량 (1 이상, 4.9.1.1.2) |

```json
{
  "performanceId": 1,
  "quantity": 2
}
```

#### 응답: `201 Created`

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 예약 식별자 |
| `performanceId` | integer | 공연 식별자 |
| `quantity` | integer | 예약 수량 |
| `unitPrice` | integer | 예약 당시 티켓 가격 (4.9.1.4) |
| `totalPrice` | integer | 예약 금액 (`unitPrice` × `quantity`) |
| `status` | string | 예약 상태. 신청 직후에는 항상 `PENDING_PAYMENT`(결제 대기, 4.9.1.2) |
| `reservedAt` | string | 예약 일시 |
| `paymentDeadlineAt` | string | 결제 제한 시각. 예약 일시 10분 후와 공연 일시 중 이른 시각 (4.9.1.2.1) |

```json
{
  "id": 10,
  "performanceId": 1,
  "quantity": 2,
  "unitPrice": 50000,
  "totalPrice": 100000,
  "status": "PENDING_PAYMENT",
  "reservedAt": "2026-12-05T12:00:00.123456",
  "paymentDeadlineAt": "2026-12-05T12:10:00.123456"
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | 요청값이 필수 여부·형식·조건을 만족하지 않음 (`quantity` < 1 포함) |
| `PERFORMANCE_NOT_FOUND` | 404 | 공연이 존재하지 않음 |
| `NOT_ON_SALE` | 409 | 판매 시작 일시 ≤ 현재 시각 < 판매 종료 일시를 만족하지 않음 |
| `INSUFFICIENT_STOCK` | 409 | 예약 수량 > 잔여 판매 수량. 처리 시점에 확보할 수 있었던 잔여 판매 수량(동시에 처리 중인 다른 예약이 확보한 수량 제외)을 `remainingQuantity`로 함께 반환 (4.9.1.1.3) |
| `STOCK_BUSY` | 503 | 같은 공연의 공연 정보 수정이 진행 중이라 공연 락을 3초 안에 얻지 못함 |

```json
{
  "type": "about:blank",
  "title": "Conflict",
  "status": 409,
  "detail": "잔여 판매 수량이 부족합니다.",
  "instance": "/api/v1/reservations",
  "code": "INSUFFICIENT_STOCK",
  "remainingQuantity": 2
}
```

오류가 여러 개 해당하면 아래 우선순위가 높은(숫자가 작은) 그룹의 오류를 먼저 반환합니다.

| 우선순위 | 오류 그룹 | 오류 |
|---|---|---|
| 1 | 요청 파싱·형식 오류 | 요청값 형식 오류 (`400`, 코드 없음) |
| 2 | 처리 혼잡 | `STOCK_BUSY` |
| 3 | 대상 리소스 확인 | `PERFORMANCE_NOT_FOUND` |
| 4 | 상태 기반 업무 규칙 | `NOT_ON_SALE` |
| 5 | 예약 수량에 기대는 검증 | `INSUFFICIENT_STOCK` |

### 5.2. 내 예약 목록 조회

`GET /api/v1/reservations` · 인증 필요(회원, 관리자) · 기능정의서 4.10

#### 요청

| 파라미터 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `status` | query | string | X | 조회할 예약 상태(아래 예약 상태 참고). 여러 값은 반복하거나 쉼표로 구분해 지정하며, 두 방식을 섞을 수는 없습니다. 예: `?status=PENDING_PAYMENT&status=EXPIRED`, `?status=PENDING_PAYMENT,EXPIRED`. 값은 대소문자를 구분하고, 값 앞뒤의 공백은 무시합니다. 빈 값(공백만 있는 값 포함)은 무시하며, 생략하거나 모두 빈 값이면 모든 상태를 조회합니다. |

- 로그인한 회원 본인이 신청한 예약만 조회합니다(4.10.1.1).
- `status`는 조회 시점의 상태로 비교합니다. 결제 제한 시각이 지난 결제 대기 예약은 `EXPIRED`로 조회됩니다(아래 예약 상태 참고).
- 만료된 예약이 필요 없으면 보여줄 상태만 `status`로 지정합니다. 예: `?status=PENDING_PAYMENT`
- 정렬: 예약 식별자 내림차순(최근 신청한 예약이 먼저)
- 페이징 없이 조건에 맞는 예약을 모두 반환합니다.

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `reservations` | array | 예약 목록. 조건에 맞는 예약이 없으면 빈 배열 |
| `reservations[].id` | integer | 예약 식별자 |
| `reservations[].performance.id` | integer | 공연 식별자 |
| `reservations[].performance.title` | string | 공연명 |
| `reservations[].performance.performanceAt` | string | 공연 일시 |
| `reservations[].quantity` | integer | 예약 수량 |
| `reservations[].totalPrice` | integer | 예약 금액 |
| `reservations[].status` | string | 예약 상태 (아래 예약 상태 참고) |
| `reservations[].paymentDeadlineAt` | string \| null | 결제 제한 시각. 결제 대기(`PENDING_PAYMENT`)일 때만 값이 있고, 그 외에는 `null` (4.10.1.2.1) |

```json
{
  "reservations": [
    {
      "id": 10,
      "performance": {
        "id": 1,
        "title": "콘서트1",
        "performanceAt": "2026-12-20T19:00:00"
      },
      "quantity": 2,
      "totalPrice": 100000,
      "status": "PENDING_PAYMENT",
      "paymentDeadlineAt": "2026-12-05T12:10:00.123456"
    }
  ]
}
```

#### 예약 상태

| 값 | 의미 |
|---|---|
| `PENDING_PAYMENT` | 결제 대기. 현재 시각 < 결제 제한 시각 |
| `PAYMENT_IN_PROGRESS` | 결제 중. 결제 결과를 기다리는 중이며, 결제 제한 시각이 지나도 만료되지 않음 (4.13.1.5) |
| `CONFIRMED` | 예약 확정. 결제에 성공함 (4.13.1.2) |
| `EXPIRED` | 만료. 결제 대기 중 결제 제한 시각이 지남 (4.9.2.1) |
| `CANCELED` | 취소. 회원이 예약을 취소함 (4.12.1.3) |

- 조회 시점의 현재 시각으로 상태를 판정합니다. 결제 제한 시각이 지난 결제 대기 예약은 만료 처리 전이라도 만료로 봅니다.
- 결제 제한 시각 직전에 결제 요청과 조회가 겹치면, 결제 중인 예약이 해당 조회 응답에서만 `EXPIRED`로 나올 수 있습니다. 다시 조회하면 `PAYMENT_IN_PROGRESS` 또는 결제 결과에 따른 상태로 나옵니다.

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | 1. `status`에 예약 상태 표에 없는 값이 있음(예: `?status=UNKNOWN`)<br>2. `status`를 반복과 쉼표 구분을 섞어 지정함(예: `?status=PENDING_PAYMENT,EXPIRED&status=PENDING_PAYMENT`) |

### 5.3. 예약 상세 조회

`GET /api/v1/reservations/{reservationId}` · 인증 필요(회원, 관리자) · 기능정의서 4.11

#### 요청

| 필드 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `reservationId` | path | integer | O | 예약 식별자 |

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 예약 식별자 |
| `performance.id` | integer | 공연 식별자 |
| `performance.title` | string | 공연명 |
| `performance.venue` | string | 공연 장소 |
| `performance.performanceAt` | string | 공연 일시 |
| `quantity` | integer | 예약 수량 |
| `unitPrice` | integer | 예약 당시 티켓 가격 |
| `totalPrice` | integer | 예약 금액 (`unitPrice` × `quantity`) |
| `status` | string | 예약 상태 (5.2의 예약 상태 참고) |
| `reservedAt` | string | 예약 일시 |
| `paymentDeadlineAt` | string \| null | 결제 제한 시각. 결제 대기(`PENDING_PAYMENT`)일 때만 값이 있고, 만료 등 그 외에는 `null` (4.11.1.2.1) |

```json
{
  "id": 10,
  "performance": {
    "id": 1,
    "title": "콘서트1",
    "venue": "장소A",
    "performanceAt": "2026-12-20T19:00:00"
  },
  "quantity": 2,
  "unitPrice": 50000,
  "totalPrice": 100000,
  "status": "PENDING_PAYMENT",
  "reservedAt": "2026-12-05T12:00:00.123456",
  "paymentDeadlineAt": "2026-12-05T12:10:00.123456"
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `reservationId`가 정수가 아님 |
| `RESERVATION_NOT_FOUND` | 404 | 예약이 없거나 다른 회원의 예약임(4.11.1.1). |

### 5.4. 결제

`POST /api/v1/reservations/{reservationId}/payment` · 인증 필요(회원, 관리자) · 기능정의서 4.13

#### 요청

| 필드 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `reservationId` | path | integer | O | 예약 식별자 |

#### 응답: `200 OK`

결제에 성공했을 때만 `200`을 반환합니다. 결제 실패는 `402` 오류로 반환합니다.

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 결제 식별자 |
| `reservationId` | integer | 예약 식별자 |
| `amount` | integer | 결제 금액 |
| `status` | string | 결제 상태. 성공 응답에서는 항상 `SUCCEEDED` |
| `reservationStatus` | string | 예약 상태. 성공 응답에서는 항상 `CONFIRMED` |
| `paidAt` | string | PG사가 결제를 승인한 일시 (마이크로초 6자리). |

```json
{
  "id": 100,
  "reservationId": 10,
  "amount": 100000,
  "status": "SUCCEEDED",
  "reservationStatus": "CONFIRMED",
  "paidAt": "2026-12-05T12:01:00.123456"
}
```

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `reservationId`가 정수가 아님 |
| `RESERVATION_NOT_FOUND` | 404 | 예약이 없거나 다른 회원의 예약임 |
| `PAYMENT_IN_PROGRESS` | 409 | 같은 예약의 결제가 진행 중임 (4.13.1.4) |
| `RESERVATION_NOT_PAYABLE` | 409 | 예약 확정 등 결제 대기가 아닌 예약임 |
| `PAYMENT_DEADLINE_PASSED` | 409 | 현재 시각 ≥ 결제 제한 시각이거나 이미 만료된 예약임 (4.13.1.1) |
| `STOCK_BUSY` | 503 | 같은 공연의 공연 정보 수정이 진행 중이라 공연 락을 3초 안에 얻지 못함 |
| `PAYMENT_FAILED` | 402 | PG사가 결제를 거절함. 예약은 결제 대기로 돌아가며 결제 제한 시각 전까지 다시 결제할 수 있음. 실패 사유를 `failureReason`으로 함께 반환 (4.13.1.3) |
| `PAYMENT_RESULT_UNKNOWN` | 503 | PG사 응답을 받지 못했거나, PG사가 처리 중이라고 응답했거나, 결제 결과를 반영하지 못해 결과를 알 수 없음. 예약은 결과가 확인될 때까지 결제 중으로 남음 (4.13.1.4.1) |
| `PAYMENT_CANCELED` | 409 | 입장 제한 시각 이후 결제 승인을 받음. 예약은 만료되고 결제는 취소됨. PG사 취소 요청이 실패해도 같은 오류를 반환하며, 취소는 시스템이 다시 요청함 (4.13.1.8) |

```json
{
  "type": "about:blank",
  "title": "Payment Required",
  "status": 402,
  "detail": "결제에 실패했습니다.",
  "instance": "/api/v1/reservations/10/payment",
  "code": "PAYMENT_FAILED",
  "failureReason": "한도 초과"
}
```

- `PAYMENT_FAILED`는 결제 시도를 기록한 뒤 반환합니다. 같은 요청을 다시 보내면 새 결제 시도로 처리됩니다.

오류가 여러 개 해당하면 아래 우선순위가 높은(숫자가 작은) 그룹의 오류를 먼저 반환합니다.

| 우선순위 | 오류 그룹 | 오류 |
|---|---|---|
| 1 | 요청 파싱·형식 오류 | 요청값 형식 오류 (`400`, 코드 없음) |
| 2 | 대상 리소스 확인 | `RESERVATION_NOT_FOUND` |
| 3 | 처리 혼잡 | `STOCK_BUSY` |
| 4 | 상태 기반 업무 규칙 | `PAYMENT_IN_PROGRESS`, `PAYMENT_DEADLINE_PASSED`, `RESERVATION_NOT_PAYABLE` |
| 5 | 결제 결과 | `PAYMENT_FAILED`, `PAYMENT_RESULT_UNKNOWN`, `PAYMENT_CANCELED` |

### 5.5. 예약 취소

`POST /api/v1/reservations/{reservationId}/cancel` · 인증 필요(회원, 관리자) · 기능정의서 4.12

#### 요청

| 필드 | 위치 | 타입 | 필수 | 설명 |
|---|---|---|---|---|
| `reservationId` | path | integer | O | 예약 식별자 |

#### 응답: `200 OK`

| 필드 | 타입 | 설명 |
|---|---|---|
| `id` | integer | 예약 식별자 |
| `status` | string | 예약 상태. 항상 `CANCELED` |

```json
{
  "id": 10,
  "status": "CANCELED"
}
```

- 결제 대기(`PENDING_PAYMENT`)와 예약 확정(`CONFIRMED`) 예약을 취소할 수 있습니다(4.12.1.2). 취소한 예약의 수량은 다시 판매합니다(4.12.1.4).
- 예약 확정 예약은 예약을 취소한 뒤 PG사에 결제 취소를 요청합니다. 결제 취소 요청이 실패해도 `200`을 반환하며, 결제 취소는 시스템이 다시 요청합니다(4.12.1.2.2).

#### 오류

| code | status | 상황 |
|---|---|---|
| - | 400 | `reservationId`가 정수가 아님 |
| `RESERVATION_NOT_FOUND` | 404 | 예약이 없거나 다른 회원의 예약임 |
| `CANCELLATION_PERIOD_ENDED` | 409 | 현재 시각 ≥ 공연 일시 (4.12.1.1) |
| `PAYMENT_IN_PROGRESS` | 409 | 결제가 진행 중인 예약임 (4.12.1.2.3) |
| `RESERVATION_NOT_CANCELABLE` | 409 | 이미 취소·만료된 예약이거나, 결제 제한 시각이 지난 결제 대기 예약임 (4.12.1.5) |
| `STOCK_BUSY` | 503 | 같은 공연의 공연 정보 수정이 진행 중이라 공연 락을 3초 안에 얻지 못했거나, 결제 처리 중이거나 다른 요청이 처리 중인 예약의 락을 3초 안에 얻지 못함 |

오류가 여러 개 해당하면 아래 우선순위가 높은(숫자가 작은) 그룹의 오류를 먼저 반환합니다.

| 우선순위 | 오류 그룹 | 오류 |
|---|---|---|
| 1 | 요청 파싱·형식 오류 | 요청값 형식 오류 (`400`, 코드 없음) |
| 2 | 대상 리소스 확인 | `RESERVATION_NOT_FOUND` |
| 3 | 처리 혼잡 | `STOCK_BUSY` |
| 4 | 상태 기반 업무 규칙 | `RESERVATION_NOT_CANCELABLE` → `CANCELLATION_PERIOD_ENDED` → `PAYMENT_IN_PROGRESS` |
