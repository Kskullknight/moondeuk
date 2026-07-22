# Java 코딩 컨벤션

> 출처: [네이버 캠퍼스 핵데이 Java 코딩 컨벤션](https://naver.github.io/hackday-conventions-java/)
> 이 문서는 팀 공통으로 따르는 Java 코딩 컨벤션이다. 원문을 기준으로 하며, 상세·최신 내용은 위 링크를 참고한다.

## 1. 파일 공통 요건

- **1.1 파일 인코딩은 UTF-8** — 모든 소스와 텍스트 문서는 UTF-8로 통일한다.
- **1.2 새줄 문자는 LF** — Unix 형식의 LF(0x0A)를 사용하고 Windows CRLF를 섞지 않는다.
- **1.3 파일의 마지막에는 새줄** — 파일 끝은 반드시 새줄 문자(LF)로 종료한다.

## 2. 이름 지정 규칙 (Naming)

- **2.1 식별자 문자 범위** — 영문, 숫자, 언더스코어(`_`)만 허용한다. (금지: `[^A-Za-z0-9_]`)
- **2.2 한국어 발음 표기 금지**
  - ❌ `moohyungJasan` (무형자산)
  - ✅ `intangibleAssets`
- **2.3 대문자 약어 목록 명시** — 프로젝트별로 대문자 표기할 약어를 명시한다.
  - 약어 목록 없음: `HttpApiUrl`
  - `API`만 대문자: `HttpAPIUrl`
  - 모두 대문자: `HTTPAPIURL`
- **2.4 패키지 이름은 소문자**
  - ❌ `com.navercorp.apiGateway`, `com.navercorp.api_gateway`
  - ✅ `com.navercorp.apigateway`
- **2.5 클래스/인터페이스는 대문자 카멜표기법**
  - ❌ `reservation`, `Accesstoken`
  - ✅ `Reservation`, `AccessToken`
- **2.6 클래스 이름은 명사 사용** — 클래스명은 명사나 명사절로 짓는다.
- **2.7 인터페이스는 명사/형용사 사용**
  - ✅ `RowMapper`, `AutoClosable`
- **2.8 테스트 클래스는 'Test' 접미사**
  - ✅ `WatcherTest`
- **2.9 메서드는 소문자 카멜표기법** — 첫 단어는 소문자, 이후 단어는 첫 글자 대문자.
- **2.10 메서드는 동사/전치사로 시작**
  - 동사: `renderHtml()`
  - 전환: `toString()`
  - Builder 패턴: `withUserId(String id)`
- **2.11 상수는 대문자와 언더스코어** — `static final` 필드는 모두 대문자, 단어 구분은 언더스코어.
  - ✅ `UNLIMITED = -1`
  - ✅ `POSTAL_CODE_EXPRESSION = "POST"`
- **2.12 변수는 소문자 카멜표기법**
  - ❌ `Authorized`, `AccessToken`
  - ✅ `authorized`, `accessToken`
- **2.13 1글자 변수명 금지 (임시 제외)** — 메서드 블록 이상 범위는 1글자 이름 불가. 반복문 인덱스/람다는 허용.
  - ❌ `HtmlParser p = new HtmlParser();`
  - ✅ `HtmlParser parser = new HtmlParser();`

## 3. 선언 규칙 (Declarations)

- **3.1 파일당 1개의 탑레벨 클래스** — 소스 파일에는 탑레벨 클래스를 1개만 둔다.
- **3.2 와일드카드는 static import만 허용**
  - ❌ `import java.util.*;`
  - ✅ `import java.util.List;`
- **3.3 제한자 선언 순서** — `public protected private abstract static final transient volatile synchronized native strictfp`
- **3.4 애너테이션 후 새줄** — 파라미터 없는 애너테이션은 같은 줄 허용.
  ```java
  @RequestMapping("/guests")
  public void findGuests() {}

  @Override public void destroy() {}
  ```
- **3.5 한 줄에 한 문장**
  - ❌ `int base = 0; int weight = 2;`
  - ✅ 각 문장을 별도 줄에
- **3.6 선언문당 변수 1개**
  - ❌ `int base, weight;`
  - ✅ `int base;` / `int weight;`
- **3.7 배열 대괄호는 타입 뒤**
  - ❌ `String names[];`
  - ✅ `String[] names;`
- **3.8 long형 값에 'L' 붙이기**
  - ❌ `long base = 54423234211l;`
  - ✅ `long base = 54423234211L;`
- **3.9 특수 문자는 전용 선언 방식**
  - ❌ `System.out.println("---\012---");`
  - ✅ `System.out.println("---\n---");`

## 4. 들여쓰기 (Indentation)

- **4.1 하드탭 사용** — 탭 문자를 사용하고 스페이스로 대체하지 않는다.
- **4.2 탭 크기는 4 스페이스** — 1개 탭 = 4 스페이스 크기로 에디터를 설정한다.
- **4.3 블록 들여쓰기** — 클래스, 메서드, 제어문 블록마다 1단계씩 추가 들여쓴다.

## 5. 중괄호 (Braces)

- **5.1 K&R 스타일** — 줄 끝에서 여는 중괄호를 시작한다.
  ```java
  public class SearchConditionParser {
      public boolean isValidExpression(String exp) {
          if (exp == null) {
              return false;
          }
          return true;
      }
  }
  ```
- **5.2 닫는 중괄호와 같은 줄에 else/catch/finally/while**
  ```java
  } else if (condition) {
      ...
  } catch (Exception e) {
      ...
  } finally {
      ...
  } while (condition);
  ```
- **5.3 빈 블록은 같은 줄에서 닫기**
  - ✅ `public void close() {}`
- **5.4 조건/반복문에 중괄호 필수**
  - ❌ `if (exp == null) return false;`
  - ✅ 항상 중괄호 사용

## 6. 줄바꿈 (Line-wrapping)

- **6.1 최대 줄 너비는 120자**
- **6.2 package/import는 한 줄로** — `package`, `import` 선언은 중간에 줄바꿈하지 않는다.
- **6.3 줄바꿈 후 추가 들여쓰기** — 줄바꿈 후 최소 1단계 추가 들여쓰기.
  ```java
  AbstractAggregateRootTest.AggregateRoot proxyAggregateRoot =
          em.getReference(...);
  ```
- **6.4 줄바꿈 허용 위치**
  - `extends`, `implements`, `throws` 후
  - 시작 소괄호 `(` 후
  - 콤마 `,` 후
  - 점 `.` 전
  - 연산자 전(`+`, `-`, `*`, `/`, `%`, `==`, `!=`, `>=`, `>`, `<=`, `<`, `&&`, `||`, `&`, `|`, `^`, `>>>`, `>>`, `<<`, `?`, `instanceof`)

## 7. 빈 줄 (Blank lines)

- **7.1 package 선언 후 빈 줄**
  ```java
  package com.naver.lucy.util;

  import java.util.Date;
  ```
- **7.2 import 순서와 그룹별 빈 줄** — 그룹 간 빈 줄 삽입, 같은 그룹 내 알파벳 순 정렬.
  1. static imports
  2. `java.*`
  3. `javax.*`
  4. `org.*`
  5. `net.*`
  6. `com.*` (8~10 제외)
  7. 기타 패키지
  8. `com.nhncorp.*`
  9. `com.navercorp.*`
  10. `com.naver.*`
  ```java
  import java.util.Date;
  import java.util.List;

  import javax.naming.NamingException;

  import org.apache.commons.logging.Log;
  import org.springframework.util.Assert;

  import com.google.common.base.Function;

  import com.naver.lucy.util.AnnotationUtils;
  ```
- **7.3 메서드 사이에 빈 줄**
  ```java
  public void setId(int id) {
      this.id = id;
  }

  public void setName(String name) {
      this.name = name;
  }
  ```

## 8. 공백 (Whitespace)

- **8.1 줄 끝 공백 없음** — 탭이나 공백으로 줄을 종료하지 않는다.
- **8.2 대괄호 뒤 공백**
  - ❌ `int[]masks = new int[]{0, 1, 1};`
  - ✅ `int[] masks = new int[] {0, 1, 1};`
- **8.3 중괄호 주변 공백** — 여는 중괄호 `{` 앞에 공백, 닫는 중괄호 `}` 뒤 키워드 앞에 공백.
- **8.4 제어문 키워드와 소괄호 사이 공백** — `if`, `for`, `while`, `catch`, `synchronized`, `switch`.
  - ✅ `if (maxLine > LIMITED) {`
- **8.5 식별자와 소괄호 사이 공백 없음**
  - ❌ `public StringProcessor () {}`
  - ✅ `public StringProcessor() {}`
- **8.6 타입 캐스팅 소괄호 내 공백 없음**
  - ❌ `( String )`
  - ✅ `(String)`
- **8.7 제네릭스 앵글 브래킷 공백** — `<` 앞은 제네릭 메서드만 공백, `<` 뒤 공백 없음, `>` 앞 공백 없음, `>` 뒤는 (메서드 레퍼런스·소괄호·메서드명이 바로 이어질 때 제외) 공백.
- **8.8 콤마/세미콜론 뒤 공백**
  - ❌ `for (int i = 0;i < length;i++)`
  - ✅ `for (int i = 0; i < length; i++)`
- **8.9 콜론 앞뒤 공백**
  ```java
  for (Customer customer : visitedCustomers) {
      AccessPattern pattern = condition ? ABUSE : NORMAL;
      case GOLD :
  ```
- **8.10 이항/삼항 연산자 앞뒤 공백**
  - ✅ `if (pattern == Access.ABNORMAL)`
  - ✅ `finalScore += weight * rawScore - absentCount;`
- **8.11 단항 연산자와 피연산자 사이 공백 없음**
  - ❌ `score[++ index]`, `rank -- `
  - ✅ `score[++index]`, `rank--`
- **8.12 주석 기호 전후 공백**
  ```java
  /*
   * 주석 시작 후 공백
   */

  System.out.print(true); // 기호 앞뒤 공백

  /* 주석 */ // 한 줄 블록 주석
  ```

## 부록

- **A. `.editorconfig`** — 프로젝트 최상위에 배치하여 에디터/IDE 간 일관된 스타일 적용. 인코딩 utf-8, 새줄 lf, 들여쓰기 tab(크기 4), 줄 길이 120.
- **B. Checkstyle** — 8.24 이상 필수. 규칙 파일 `naver-checkstyle-rules.xml`, 예외 파일 `naver-checkstyle-suppressions.xml`. 주석 제외: `// @checkstyle:off`, `// @checkstyle:on`, `// @checkstyle:ignore`.
- **C. 빌드 도구 설정** — Maven, Gradle에서 인코딩·Checkstyle·`.editorconfig` 플러그인 설정 방법 제공.
- **D. 편집기 설정** — Eclipse, IntelliJ, VI, GitHub의 포맷터·import 정렬·Checkstyle 플러그인 설정 가이드 제공.
