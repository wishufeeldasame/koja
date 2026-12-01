# AGENTS.md

이 저장소에서 일하는 AI 에이전트와 사람을 위한 작업 규칙. 주력 도구는 Antigravity, Claude Code, Codex 셋이고 OpenCode/oh-my-opencode는 선택이다. 모두 이 파일을 읽는다(Claude Code는 `CLAUDE.md`의 `@AGENTS.md`로 불러온다). 도구별 전용 지침 파일은 두지 않는다.

## 프로젝트 한 줄

한국어(일부 일본어) 게임 인터뷰·리뷰 영상 → 타임라인·화자·한국어 전사 → 일본어 번역 → 앱 안에서 검수 → Google 시트로 내보내는 **윈도우·맥 설치형 데스크톱 앱**.

## 먼저 읽을 문서

| 문서 | 내용 |
|---|---|
| `docs/private/요구사항.md` | 원본 요구사항(**비공개, 로컬에만 있음**). 행 구성·질문 처리·검수 표시 규칙의 기준 |
| [docs/설계.md](docs/설계.md) | 확정된 구조, 데이터 모델, 처리 흐름, 마일스톤 |
| [docs/결정기록.md](docs/결정기록.md) | 무엇을 왜 정했고 무엇을 버렸는지 |
| `docs/private/샘플요청.md` | 평가용 샘플 조건(비공개) |

설계와 다른 결정을 해야 하면 코드보다 먼저 `docs/설계.md`를 고치고, `docs/결정기록.md`에 항목을 추가한다.

### 결정 기록 규칙

- **결정이 생기면 그 자리에서 바로 기록한다.** 사용자와 대화 중에 정한 것도 포함한다(기술 선택, 범위 포함/제외, 규칙, 이름 등). 작업을 끝낸 뒤로 미루지 않는다.
- 항목에는 결정, 이유, 버린 대안을 쓴다. 근거가 추측이면 "추정"이라고 적는다.
- 결정 내용은 지우거나 고치지 않고 추가만 한다. 결정이 바뀌면 새 항목을 쓰고, 이전 항목 상태를 `대체됨 → D-NNN`으로 바꾼다. 출처 추가와 오타 수정은 허용한다.
- 현재 구조에 영향이 있으면 `docs/설계.md`도 같이 고친다.

## 절대 규칙

1. **타임라인과 한국어 원문은 STT 결과에서만 나온다.** LLM 출력에 시간·원문 필드를 두지 않는다. LLM은 STT 구간 ID만 참조하고, 결과는 코드로 검증한다(모든 구간 ID가 행 또는 무시 목록에 순서대로 한 번씩 쓰였는지. 한국어 후보가 있는 2회 방식 구간만 일본어 질문 행과 한국어 행에 한 번씩 함께 쓸 수 있다, D-045). 인터뷰 영상에서는 질문자·답변자 발언만 행으로 만들고, 번역가 발언과 관계자 잡담은 무시 목록에 넣는다(D-031).
2. **모르면 비우고 표시한다.** 화자 이름이나 들리지 않는 내용을 추측해 채우지 않는다. `SPEAKER_UNSURE` / `TEXT_UNSURE` 플래그를 단다.
3. **이 저장소는 공개(Public)다. 비공개 자료는 커밋하지 않는다.**
   - 비공개 문서는 `docs/private/`, 샘플 영상·정답 시트는 `samples/`, 평가 결과는 `eval/results/`에 둔다. 셋 다 `.gitignore` 대상이다.
   - 커밋·PR·이슈·코드 주석에 샘플 전사 내용, 실제 출연자 이름, 요구사항 원문을 옮기지 않는다. 예시는 `선수A`, `화자 미확인 1` 같은 가명으로 쓴다.
   - 샘플마다 외부 AI 전송 허용 여부를 `samples/README.md`에 적는다. 적혀 있지 않은 샘플은 **금지**로 본다. 금지된 샘플을 외부 API로 보내지 않는다.
4. **API 키·OAuth 토큰은 저장소와 로그에 남기지 않는다.** OS 키체인에 둔다.
5. **GPU는 한 번에 한 단계만 쓴다.** 8GB VRAM 카드 기준으로 맞춘다. 단계가 끝나면 엔진을 내린다.

## 기술스택

- Java 25 LTS, JavaFX, Gradle, jpackage
- 내장 바이너리: ffmpeg(LGPL 빌드), llama.cpp `llama-server`, whisper.cpp `whisper-server`(둘 다 Win CUDA / Mac Metal)
- 로컬 STT: whisper-server(large-v3-turbo), 2회 방식(D-039, D-040). VAD·화자 구분: sherpa-onnx Java(CPU)
- Google Sheets API v4 + OAuth Desktop(루프백 + PKCE), 스코프 `drive.file`

새 의존성은 표준 라이브러리나 이미 있는 의존성으로 안 될 때만 추가하고, 이유를 커밋 메시지에 쓴다.

## 디렉터리

지금 있는 것:

```
AGENTS.md       작업 규칙 (모든 AI 도구 공통)
CLAUDE.md       Claude Code용. AGENTS.md를 불러오기만 함
CHANGELOG.md    변경 이력
README.md       프로젝트 소개
docs/           공개 문서 (설계, 결정 기록)
  private/      비공개 문서 (커밋 금지)
.agents/agents/ 프로젝트 에이전트 원본
.claude/ .codex/ .opencode/   도구별 에이전트 파일 (생성물)
scripts/        저장소 관리 스크립트 (sync_agents.py, bundle_ffmpeg.sh, bundle_whisper.sh, bundle_llama.sh)
.github/        PR 양식, CI (pr-checks.yml, build.yml)
settings.gradle.kts, gradlew, gradle/   Gradle 빌드 (Kotlin DSL)
app/            JavaFX 앱 (모듈 `koja`, 패키지 `koja.*`)
  build.gradle.kts
  src/main/java/module-info.java
  src/main/java/koja/ui    화면 (진입점 KojaApp)
poc/            M0 비교 실험 스크립트 (Python + uv, 앱과 분리). 사용법 poc/README.md, 윈도우 측정 poc/WINDOWS.md
  src/main/java/koja/core  Project 모델, project.json 저장/로드 (ProjectStore), stt.json·diar.json (StageStore)
  src/main/java/koja/engine  단계 엔진 인터페이스(Transcriber / Diarizer / LlmClient / FrameReader), 로컬 LLM 클라이언트(LlamaServerClient, LlamaModel), 순차 파이프라인 (Pipeline), sherpa-onnx 로컬 VAD(Vad)·CAM++ 화자 구분(SherpaDiarizer)·모델 명세(SherpaModels)·네이티브 로더(SherpaNative)·WAV 읽기(WavAudio)
  src/main/java/koja/engine/whisper  로컬 STT 2회 방식 (WhisperTranscriber: whisper-server 호출, 응답 파싱, WAV 자르기)
  src/main/java/koja/media    ffmpeg 호출 (가져오기: audio.wav, proxy.mp4)
  src/main/java/koja/runtime  ffmpeg 위치·인코더(Ffmpeg), whisper-server 위치·실행·모델(WhisperServer), llama-server 위치·실행 환경(LlamaServer), 데이터·모델·엔진 경로(AppPaths), 모델 다운로드(ModelStore), 윈도우 엔진 받기·설치(EngineStore), 로컬 HTTP 서버(LocalServer), OS 비밀값 보관(SecretStore)
  src/main/java/koja/export   구글 OAuth 로그인(루프백 + PKCE), drive.file PoC(DriveFolderPoc)
  src/test/java/           JUnit 테스트
```

M1 이후 생길 것:

```
app/src/main/java/koja/
  core     검증기
  engine   Transcriber / Diarizer / LlmClient / FrameReader 구현
  media    프레임 추출 등 ffmpeg 호출 추가
  runtime  내장 바이너리(번들 ffmpeg 포함)·모델 관리
  export   Google Sheets 내보내기
eval/           평가 스크립트와 결과 (results/ 아래 날짜별)
samples/        샘플 영상·정답 시트, README.md(외부 전송 허용 표) (커밋 금지)
```

## 엔진 추가 규칙

- 단계별 인터페이스(`Transcriber`, `Diarizer`, `LlmClient`, `FrameReader`)를 구현한다. 로컬과 외부 구현은 같은 인터페이스를 쓴다.
- 엔진은 단계 결과 파일(`stt.json`, `diar.json`, `rows.json` …)만 만든다. 다른 단계 파일을 고치지 않는다.
- 외부 API 구현은 모델 이름과 가격을 하드코딩하지 않고 설정으로 둔다. 모델명·가격은 자주 바뀐다.

## 크로스 플랫폼

맥에서 개발하고 윈도우에서 주로 쓴다. 맥에서 돌아간다고 윈도우에서 돌아가는 게 아니다.

- 경로는 `java.nio.file.Path`로만 다룬다. 구분자를 문자열로 붙이지 않는다. 한글·공백이 든 경로를 가정한다.
- 파일·프로세스 입출력은 UTF-8을 명시한다. 윈도우 기본 인코딩에 기대지 않는다.
- 외부 프로세스는 `ProcessBuilder` + 인자 리스트로 실행한다. 셸 문자열을 조립하지 않는다.
- OS·GPU별 분기(CUDA / Metal, 실행파일 확장자, 데이터 폴더)는 `runtime` 패키지 한곳에 모은다.
- CUDA 경로는 맥에서 테스트할 수 없다. 윈도우 실기(데스크톱 한 대면 충분, D-043)에서 확인했는지 PR에 적는다.

## 빌드·실행·테스트

지금 쓸 수 있는 명령:

```bash
python3 scripts/sync_agents.py --check   # 에이전트 생성 파일이 원본과 맞는지
./gradlew run        # 앱 실행
./gradlew test       # 테스트 (ffmpeg가 PATH에 없으면 가져오기 테스트는 건너뜀)
./gradlew build      # 컴파일 + 테스트 + JPMS 모듈 경로 네이티브 로딩 확인(verifyModuleNativeLoad) (CI build.yml이 맥·윈도우에서 돌림)
scripts/bundle_ffmpeg.sh   # 설치파일에 넣을 LGPL ffmpeg를 app/build/ffmpeg에 (맥: 소스 빌드 약 1분, 윈도우: Git Bash에서 다운로드)
scripts/bundle_whisper.sh  # 맥 설치파일에 넣을 whisper-server를 app/build/whisper에 (CMake로 Metal 소스 빌드 약 30초). 윈도우는 개발용(CUDA 12.4 빌드 735MB, CUDA DLL은 app/build/cuda). 윈도우 설치판은 앱이 처음 실행할 때 받는다
scripts/bundle_llama.sh    # 맥 설치파일에 넣을 llama.cpp b12655 llama-server를 app/build/llama에 (arm64 Metal). 윈도우 x64 CUDA는 개발용(공유 CUDA DLL은 app/build/cuda)
./gradlew oauthPoc --args="<폴더 ID>"   # 실제 구글 로그인 후 drive.file로 시트를 만들 수 있는 위치 확인(KOJA_GOOGLE_CLIENT_ID·KOJA_GOOGLE_CLIENT_SECRET 필요, CI에서 안 돌림)
./gradlew jpackage  # 현재 OS용 설치파일을 app/build/jpackage에 (맥 .dmg / 윈도우 .msi). 버전은 -PappVersion=1.2.3. 맥은 app/build/ffmpeg·whisper·llama, 윈도우는 app/build/ffmpeg가 없으면 실패. 윈도우는 사용자별 설치(기본 %LOCALAPPDATA%\koja-app, 받은 모델·엔진은 설치 폴더 밖 %LOCALAPPDATA%\koja)
```

- 윈도우에서는 `gradlew.bat`을 쓴다.
- 윈도우에서 `.msi`를 직접 만들려면 [WiX Toolset](https://wixtoolset.org/)이 설치되어 있고 PATH에 있어야 한다(jpackage가 요구). 맥 `.dmg`는 추가 도구가 필요 없다. 맥에서 ffmpeg를 빌드하려면 Xcode 명령줄 도구가, whisper-server를 빌드하려면 CMake도 있어야 한다(`brew install cmake` 또는 `uv tool install cmake`).
- JDK 25가 없어도 된다. Gradle 툴체인이 처음 빌드할 때 받아 `~/.gradle/jdks`에 둔다. Gradle을 실행할 JDK(17 이상)는 있어야 한다.

- 새 로직(파서, 검증기, 시간 변환, 행 묶기)에는 작은 단위 테스트를 붙인다.
- STT·번역 품질 변화는 `eval/` 평가로 확인하고 결과 파일을 남긴다.

## Git·PR

- 브랜치는 둘이다. `develop`(기본 브랜치, 개발 통합)과 `main`(릴리스). 둘 다 직접 푸시할 수 없다(ruleset).
- 작업 브랜치는 `develop`에서 만들고, `develop`으로 PR을 열어 **squash** 병합한다.
- 릴리스는 `develop` → `main` PR을 **merge commit**으로 병합한다. squash나 GitHub rebase 병합은 커밋을 새로 만들어 두 브랜치 이력이 갈라진다. 릴리스 PR에서 `CHANGELOG.md`의 `Unreleased`를 버전으로 바꾼다.
- 작업 브랜치 이름은 `<종류>/<짧은 설명>`, 예: `feat/review-table`, `docs/decision-log`.
- 커밋은 작은 단위로 하고, 메시지는 Conventional Commits 형식으로 쓴다. squash 병합 커밋 메시지는 PR 제목이므로 PR 제목도 같은 형식으로 쓴다.
- 리뷰 흐름: **구현 전 사전 숙지** → 구현·푸시 전 자가 점검 및 로컬 검사(`./gradlew test`, `python3 scripts/sync_agents.py --check`, `git diff --stat`으로 비공개 경로 확인) → **draft PR** 업로드 → **작성한 도구와 다른 모델**이 리뷰하고 결과를 PR 코멘트로 기록(최대 3회 상한, D-084) → 수정·회귀 확인 후 draft 해제·병합.
  - **구현 전 사전 숙지 (실수 예방)**:
    - 코드를 쓰기 전에 `docs/설계.md`, `docs/결정기록.md` 관련 결정, `docs/private/요구사항.md`(로컬 참조만)와 **이미 구현된 인접 모듈·기존 코드 패턴·테스트**를 먼저 읽고 프로젝트 구조와 기존 불변식(ID 규칙, 저장 포맷 하위 호환, 파일·잠금·엔진 수명주기, 크로스 플랫폼 제약)을 꼼꼼히 파악한다.
    - 변경 영향 범위와 엣지 케이스(취소·실패 복구, 경로 겹침, 한글·공백 경로, 인코딩, 경계값)를 먼저 정리한 뒤 구현해 추측성 구현·중복 구현·회귀를 막는다.
  - **PR 전 자가 점검**: draft PR을 올리기 전에 작성자가 `spec-reviewer`·`cross-platform-checker` 관점 점검과 경계·회귀 단위 테스트를 먼저 마쳐 1차 리뷰 지적 자체를 최소화한다.
  - **리뷰어 분산 (D-085)**: 작성 도구와 다른 모델이 리뷰한다. Antigravity는 워커로만 쓰고 리뷰를 맡지 않는다.
    - Antigravity 작성 PR → Codex. Codex 한도가 끝나면 Claude Code Sonnet(`/code-review`)
    - Claude Code 작성 PR → Codex. Codex 한도가 끝나면 draft로 두고 기다린다
    - Codex 작성 PR → Claude Code
  - **리뷰 최대 3회 상한 (D-084)**:
    - 1차 본리뷰: 전체 diff 검토. 확실한 문제(P1·명백한 버그·보안·데이터 손실)를 한 번에 묶어 고치고, 취향 지적은 사용자 선택지로 남긴다.
    - 2차 재리뷰: 수정 커밋(`git show`) 중심 회귀·누락 확인. 확실한 문제가 없으면 여기서 draft를 해제한다.
    - 3차 최종 확인(상한): 2차에서 남은 확실한 문제를 추가 수정한 경우에만 1회 더 확인하고 최대 3회로 마친다. 상한 이후 새로 나오는 미세 P2·P3·취향 지적은 후속 목록에 남기고 draft를 해제한다(새 P1 치명 버그만 예외).
    - **재리뷰 범위 (D-086)**: 2·3차는 직전 리뷰 대상 커밋 이후의 수정분만 리뷰한다. `develop` 기준으로 다시 돌리지 않는다.
      - Codex: `git branch -f review-base/<PR번호> <직전 리뷰 대상 커밋>` 뒤 `codex-review` 스킬을 `--base review-base/<PR번호>`로 실행한다.
      - Claude Code: 리뷰 지시에 범위 `review-base/<PR번호>..HEAD`를 적는다.
      - 리뷰 코멘트에 리뷰한 범위(`<직전 커밋>..<대상 커밋>`)를 적는다.
      - 리뷰 중에는 작업 브랜치에 `develop`을 병합하지 않는다. 병합분까지 재리뷰 범위에 들어간다. 충돌로 꼭 병합해야 하면 병합 커밋을 새 기준으로 삼는다.
  - 저장소가 공개라 리뷰 코멘트에도 샘플 전사, 실제 출연자 이름, 요구사항 원문을 쓰지 않는다.
  - 리뷰를 못 돌렸으면 draft로 두고 병합하지 않으며, 그 사실을 PR 설명에 쓴다.
  - 리뷰 결과는 `gh pr comment`로 PR에 남긴다. 작성자와 리뷰어가 같은 GitHub 계정이라 정식 승인(Approve)은 못 쓴다. 코멘트 머리말에 리뷰한 도구를 적고(예: `## 리뷰: Claude Code`, `## 리뷰: Antigravity (Gemini)`, `## 리뷰: Codex`), 확실한 문제 / 취향 지적 / 확인한 것으로 나눈다. 수정 후 재리뷰는 새 코멘트로 남긴다.
  - 리뷰어 도구가 안 돌면(미설치, 인증 실패, 타임아웃, 한도 소진) 다른 교차 모델이나 `/code-review`로 대신하고, 모두 못 돌리면 draft로 두고 병합하지 않는다.
  - **코드를 바꾸지 않는 PR**(문서·PR 양식·CI 설정 등)은 리뷰와 `./gradlew test`를 생략할 수 있다. 이때 PR 설명에 "코드 변경 없음, 리뷰 생략"을 쓰고, `sync_agents.py --check`와 비공개 경로 확인은 그대로 한다. 코드가 한 줄이라도 바뀌면 위 리뷰 흐름을 따른다.
  - 이 절이 리뷰 흐름의 기준이다. 전역 지침에는 리뷰 규칙을 두지 않는다.
- PR 설명에는 다음을 적는다: 맥/윈도우 중 어디서 확인했는지, 평가를 돌렸다면 수치 요약(전사 예시는 넣지 않음). 양식은 `.github/pull_request_template.md`.

### PR마다 문서화

PR 하나에 코드와 문서를 함께 넣는다. 문서를 다음 PR로 미루지 않는다.

- **`CHANGELOG.md`**: `Unreleased`에 이 PR의 변경을 한 줄씩 추가한다(추가 / 변경 / 수정 / 삭제).
- **바뀐 내용이 설명된 문서**를 같이 고친다.
  - 구조·데이터 모델·처리 흐름 → `docs/설계.md`
  - 빌드·실행·테스트 명령, 작업 규칙 → `AGENTS.md`
  - 사용자가 보는 기능, 설치·실행 방법 → `README.md`
  - 결정이 있었으면 → `docs/결정기록.md`
- 고칠 문서가 없으면 PR 설명에 "문서 변경 없음"과 이유를 쓴다.

### PR 검사 (CI, `.github/workflows/pr-checks.yml`)

아래가 실패하면 병합하지 않는다.

| 검사 | 실패 조건 | 예외 |
|---|---|---|
| 에이전트 동기화 | `scripts/sync_agents.py --check` 실패 | 없음 |
| 비공개 경로 | `docs/private/`, `samples/`, `eval/results/` 파일이 커밋돼 있음 | 없음 |
| PR 제목 | Conventional Commits 형식이 아님 | 없음 |
| CHANGELOG | PR에서 `CHANGELOG.md`를 고치지 않음 | `skip-changelog` 라벨 (CI 설정만 바꾸는 PR 등) |

결정 기록·설계 문서 갱신과 PR 양식 체크박스는 기계로 판단할 수 없어서 리뷰에서 확인한다.

## 역할 분담과 병렬 작업

| 도구 | 맡는 일 | 맡지 않는 일 |
|---|---|---|
| Claude Code Opus | 기획·설계(마일스톤 계획, `docs/설계.md`를 바꾸는 결정, 이슈 목록). 큰 작업 중 규칙에 닿는 것(파이프라인·검증기·데이터 모델, 동시성·보안), 고난도 디버깅. Codex가 쓴 PR 리뷰 | 규칙과 무관한 큰 작업, 문서, 단순 기능, 자기가 쓴 PR 리뷰 |
| Claude Code Sonnet | 허브(작업 분배: 이슈를 워커 지시문으로 바꿔 Orca로 넘기고 결과 확인·병합 판단). 규칙 근처의 작은·중간 작업. Codex 한도가 끝났을 때 Antigravity PR 리뷰 | 큰 구현, 허브 세션 안에서 구현·디버깅, 자기가 쓴 PR 리뷰 |
| Antigravity Orchestrator (계획 Carbon + 실행 Hydrogen) | 규칙과 무관한 큰 작업(기능, UI·검수 화면, 외부 연동, 큰 리팩터링, 여러 파일 디버깅) | 작업 분배, 리뷰, 파이프라인·검증기·데이터 모델을 단독으로 바꾸는 일 |
| Antigravity Orchestrator (계획 Neon + 실행 Hydrogen) | 중간 구현, 버그 수정, 기존 코드 테스트 보강 | 위와 같음 |
| Antigravity Gemini 4 Neon 단독 | 문서 작업, 외부 연동 검증 | 위와 같음 |
| Antigravity Gemini 4 Hydrogen 단독 (추론 high 이상) | 보일러플레이트, 의존성 올리기(결과를 CI가 확인하는 일만) | 위와 같음 |
| Antigravity 파트너 Claude(Sonnet·Opus) | 비상용. 한도가 아주 적어 다른 도구 한도가 끝났을 때 문구·포맷 같은 아주 작은 작업만. Orchestrator의 계획·실행 모델로도 고르지 않는다 | 규칙에 닿는 변경, 일반 구현, 리뷰 |
| Codex | Antigravity·Claude Code가 쓴 PR 리뷰, 남는 한도로 독립 기능 구현 | 자기가 쓴 PR 리뷰 |
| OpenCode (선택) | 단위 테스트, 린트·타입 정리 같은 자투리 | 규칙에 닿는 변경 |

- 큰 작업은 Opus와 Orchestrator(Carbon)가 맡는다. 규칙에 닿으면 Opus, 아니면 Orchestrator(Carbon)다. Opus 한도가 끝나도 규칙에 닿는 작업을 Antigravity로 넘기지 않고 기다린다(D-085).
- Orchestrator는 Antigravity 대화 하나 안에서 계획 모델과 실행 모델이 나눠 일하는 방식이고, 병렬 워커가 아니다. 워커 사이 분배는 허브가 한다. 허브는 지시문에 Antigravity 모델을 적는다(예: `agy --model "Orchestrator (Neon)"`). 계획·실행 모델 조합은 Antigravity 설정 `Settings > Models > Orchestrator Settings`에서 바꾼다.
- Claude Code의 Opus·Sonnet은 claude.ai와 같은 한도를 쓴다. 허브와 워커가 한도를 나눠 쓰므로 Sonnet 워커는 Claude 품질이 필요한 일에만 쓴다.
- 작업 하나는 워커 하나가 코드·단위 테스트·문서·PR까지 맡는다. 리뷰 지적도 같은 워커가 같은 PR에서 고친다. 코드 변경 없는 문서 작업만 따로 맡긴다.
- 병렬 워커는 **최대 4개**다.
- 한 작업은 워크트리 하나, 브랜치 하나를 쓴다.
- `module-info.java`, `build.gradle.kts`, `CHANGELOG.md`, `docs/설계.md`처럼 여럿이 고치는 파일은 한 워커만 맡는다.
- 작업을 맡길 때 "AGENTS.md를 읽고 절대 규칙을 지킬 것"과 건드리면 안 되는 파일을 지시문에 쓴다.
- 분배한 쪽은 결과를 확인하지 않고 병합하지 않는다.
- 어느 도구가 썼든 윈도우 CUDA 경로는 윈도우 실기에서 사람이 확인한다.

## 프로젝트 에이전트

원본은 `.agents/agents/<이름>.md` 하나다. 도구별 파일은 원본을 가리키는 얇은 껍데기이고 `scripts/sync_agents.py`가 만든다.

| 도구 | 읽는 위치 | 원본/생성 |
|---|---|---|
| Antigravity (`agy`) | `.agents/agents/*.md` | **원본** |
| Claude Code | `.claude/agents/*.md` | 생성 |
| Codex | `.codex/agents/*.toml` | 생성 |
| OpenCode / oh-my-opencode (선택) | `.opencode/agents/*.md` | 생성 |

- 에이전트를 고치거나 추가할 때는 원본만 고치고 `python3 scripts/sync_agents.py`를 돌린다. 생성 파일을 직접 고치지 않는다.
- 커밋 전에 `python3 scripts/sync_agents.py --check`가 통과해야 한다(생성 파일이 원본과 맞는지 확인).
- 원본 frontmatter에는 `name`(파일명과 같게), `description`만 쓴다. 도구별 권한·모델은 스크립트가 넣는다.

| 이름 | 언제 쓰나 |
|---|---|
| `spec-reviewer` | 파이프라인·데이터 모델·내보내기 변경이 요구사항과 설계 규칙을 지키는지 검토 |
| `cross-platform-checker` | 맥에서 짠 코드가 윈도우에서 깨질 곳(경로, 인코딩, 프로세스, GPU 분기) 점검 |
| `eval-runner` | 샘플로 STT·화자·번역 품질을 측정하고 결과를 `eval/results/`에 기록 |
| `prompt-engineer` | 5단계 구조화·6단계 비전·7단계 번역 LLM 프롬프트·JSON 스키마·청크 문맥을 실측 수치 기반으로 설계·개선 |

코드 리뷰·디버깅 같은 일반 작업은 각 도구의 기본 기능이나 사용자 전역 에이전트를 쓴다. 이 저장소에는 프로젝트 규칙이 필요한 에이전트만 둔다.

## 언어

문서와 사용자 응답은 한국어. 코드 식별자는 영어. 주석은 코드로 드러나지 않는 이유만 쓴다.
