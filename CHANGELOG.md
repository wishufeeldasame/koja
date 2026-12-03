# 변경 이력

PR마다 `Unreleased`에 한 줄씩 추가한다. 릴리스할 때 `Unreleased`를 버전 번호와 날짜로 바꾼다.
분류: 추가 / 변경 / 수정 / 삭제

## Unreleased

### 추가
- 처리 창(`koja.ui.PipelineDialog`) 7단계 번역·설정 용어집 연결(D-080·D-081·D-087): 구조화와 같은 `Opener<LlmClient>`로 `llama-server` 세션을 이어 써 한국어 행(`LINE`·`QUESTION_KO`)의 빈 `ja`를 채우고, 설정(`AppSettings`)의 LLM 모델·용어집(`LocalEngines.glossaryDir()`)을 번역 단계에 반영(`Pipeline.run` 설정 용어집 오버로드, 번역 전 용어집 사전 검증·번역 단독 이어 하기 LLM 필요 판정·가져오기 `translation.json` 덮어쓰기 방지, `ProjectLock` + `ProjectStore` SHA-256 지문으로 검수 저장과 파이프라인 저장 간 충돌 감지 포함)
- 앱 전역 설정(`koja.runtime.AppSettings`, `koja.ui.SettingsDialog`, D-082): `<데이터 폴더>/settings.json` 원자적 저장·로드(미지 필드 내성·손상 시 기본값 폴백), 파일 → 설정…(Ctrl/Cmd+,)에서 로컬 LLM 모델(Gemma 4 E4B 기본 / 26B 선택)·게임 용어집(`valorant` 기본 / 사용 안 함)·단계별 로컬/외부 엔진 선택 골격(외부 API는 M6 예정) 설정
- 검수 화면 확장(`koja.ui.ReviewView`, `ReviewEdits`, `RowSplitMerge`, `HiddenSegmentsPane`, `SpeakerDialog`, `RowSplitDialog`, `ReviewCells`, `VideoPlayerPane`): D-033 숨긴 구간(`ignoredSegIds`) 접기/펼치기 패널·행 되살리기·행 숨기기, 화자 일괄 편집(이름·확정 여부 변경 시 해당 행 표시 및 `SPEAKER_UNSURE` 갱신·화자 추가), 행 종류(`LINE`·`QUESTION_KO`·`QUESTION_JA`)·화자·플래그(`SPEAKER_UNSURE`·`TEXT_UNSURE`) 개별 토글/해제·행 분리·인접 행 병합·영상 유형 수동 지정 및 단위 테스트
- 처리 창(`koja.ui.PipelineDialog`) 5단계 구조화 LLM 연결(D-074·D-078·D-082): 설정에서 고른 `LlamaModel`과 윈도우 `llama`·`cuda` 엔진 다운로드 확인·진행률 통합, `Pipeline.run` LLM 연결 및 구조화 단계 라벨·취소/이어 하기 반영
- 7단계 번역(D-080, D-081): `ja`가 빈 한국어 행을 8행 묶음·앞 4행 문맥·화자·용어집으로 묻고 행 id 1:1 검증·재시도·행 하나씩 대체(`koja.engine.Translator`, `TranslationPrompts`, `koja.core.TranslationValidator`), 결과 파일 `translation.json`(`StageStore.TranslationResult`). `Pipeline.run(…, llm, translator, glossaryDir, listener)`에 번역 LLM을 주면 행 뒤에 번역하고, 구조화와 같은 `Opener`면 llama-server를 이어 쓴다. `LocalEngines.llm(store, model)`, `LocalEngines.glossaryDir()`
- 게임별 용어집(D-012, D-079): 형식·로더(`koja.core.Glossary`), 내장 `glossary/valorant.json`(공개 용어 최소판), 사용자 폴더 `<데이터 폴더>/glossary/<id>.json` 덧씌우기. 윈도우 설치 폴더가 이 폴더와 겹치면 다른 데이터 폴더를 쓴다(`AppPaths.overlaps`)
- 5단계 구조화(D-053~D-055, D-073·D-074): `clause` 단위 분할(`koja.core.ClauseSplitter`), 1단계 영상 분석 + 24단위·3분 청크 평탄 1:1 스키마 LLM 호출·재시도·대체 청크(`koja.engine.Structurer`, `StructuringPrompts`), 결정 변환·청크 경계 재질의·`project.json` 투영(`koja.core.StructuredRows`), 절대 규칙 1·D-045 검증기(`koja.core.StructuringValidator`), 결과 파일 `rows.json`(`StageStore.RowsResult`). `Pipeline.run`에 LLM을 주면 5단계로 행을 만든다(처리 창 연결은 W3-4), `LocalEngines.llm`
- 윈도우 엔진 온디맨드 설치(`koja.runtime.EngineStore`): whisper-server·llama-server·CUDA 런타임을 처음 전사할 때 공식 릴리스 zip에서 받아 이어 받기·SHA-256·원자적 설치로 데이터 폴더 `engines/`에 둔다. 처리 창 확인에 엔진 용량·라이선스 표시(D-077, D-078)
- 환경 변수 `KOJA_DATA_DIR`로 데이터 폴더(모델·엔진) 바꾸기(D-076)
- M2 파이프라인 통합: 가져오기 뒤 Silero VAD → 2회 방식 STT(`stt.json`) → 화자 구분(`diar.json`) → 화자 붙이기 → 구간 1개 = 행 1개(`koja.core.SegmentRows`, D-071) → `project.json` 저장 → 검수 화면. 엔진 조립 `koja.engine.LocalEngines`, 행 단계 `stages.rows`(STT·화자 구분을 새로 돌렸을 때만 다시 만듦)
- 처리 창(`koja.ui.PipelineDialog`): 빠진 로컬 모델 용량 안내 후 다운로드 진행률·취소, 단계(STT / 화자 구분) 진행률·취소, 취소·실패 안내. 처리 메뉴 → 전사·화자 구분 실행(Ctrl/Cmd+R)으로 이어 하기(D-072)
- AGENTS.md에 에이전트 역할 분담과 병렬 작업 규칙(워커 최대 4개) 추가, 코드 리뷰 기본 리뷰어를 Codex로 명시, OpenCode를 선택 도구로 변경
- 코드 변경이 없는 PR(문서·양식·CI 설정)은 리뷰와 `./gradlew test`를 생략할 수 있게 규칙과 PR 양식을 변경
- PR 양식에 로컬 검사 절을 추가하고 리뷰 절을 PR 후 리뷰 흐름(리뷰한 도구, 리뷰 코멘트 링크)에 맞게 변경
- 코드 리뷰 흐름을 "PR 전 리뷰"에서 "draft PR 업로드 → 다른 도구가 리뷰하고 PR 코멘트로 기록 → 수정 → 병합"으로 변경
- 프로젝트 문서: README, AGENTS.md(모든 AI 도구 공통 작업 규칙), 설계(docs/설계.md), 결정 기록(docs/결정기록.md)
- 프로젝트 에이전트 3종(spec-reviewer, cross-platform-checker, eval-runner). 원본은 `.agents/agents/`, Claude Code·Codex·OpenCode용 파일은 `scripts/sync_agents.py`로 생성
- PR 양식(.github/pull_request_template.md)과 PR 검사 워크플로(.github/workflows/pr-checks.yml): 에이전트 동기화, 비공개 경로, PR 제목 형식, CHANGELOG 갱신
- .gitignore(비공개 문서·샘플·평가 결과·모델·비밀값 제외), .gitattributes(줄바꿈 LF)
- M1 PR 나누기 계획(docs/설계.md 8장), 결정 D-023(Gradle Kotlin DSL)·D-024(M1 설치파일은 Actions 아티팩트로만)
- Gradle 프로젝트(Kotlin DSL, wrapper 9.9.2)와 빈 JavaFX 창(`./gradlew run`). JavaFX는 모듈 경로로 실행(D-025)
- 빌드 CI(.github/workflows/build.yml): 맥·윈도우에서 `./gradlew build`
- Project 모델과 project.json 저장/로드(`koja.core`), 단위 테스트(JUnit). JSON은 Jackson 3(D-027)
- 검수 화면(더미 데이터): 영상 + 행 표, 행 클릭 → 영상 이동, 한국어·일본어 편집 후 저장, 파일 메뉴(열기·더미 프로젝트 만들기·저장). 재생 영상 규칙 D-028, `javafx-media` 추가
- 설치파일 생성: `./gradlew jpackage`(맥 .dmg / 윈도우 .msi), CI가 OS별로 만들어 아티팩트로 올림(14일 보관, D-035)
- 가져오기(파일 메뉴): ffmpeg로 `audio.wav`(16kHz 모노)·`proxy.mp4`(720p H.264, 1초 키프레임) 생성, 진행률·취소·오류 표시, 빈 project.json 생성 후 검수 화면 열기(`koja.media`, `koja.runtime`). ffmpeg 방침 D-037, H.264 인코더 D-038
- 설치파일에 LGPL ffmpeg 9.0.2 번들: `scripts/bundle_ffmpeg.sh`(윈도우 BtbN 월말 빌드 다운로드, 맥 소스 빌드, SHA-256·GPL·인코더 검사), CI 캐시와 설치파일 안 ffmpeg 확인, 앱은 번들 ffmpeg를 먼저 찾음(D-042)
- M0 PoC 스크립트(`poc/`, Python + uv): WAV 추출, 정답 시트 파싱, 공통 VAD, STT 5종·화자 구분 3종 실행, 2회 방식 병합, 정답 시트 비교 평가, 윈도우 측정 안내(poc/WINDOWS.md)
- 번역 모델 비교 스크립트(`poc/translate.py`, `poc/mt_eval.py`): llama-server로 시트 한국어 번역, 행 ID 대응 검증, chrF·영문 용어·처리 시간·GPU 메모리. 설계 7.2에 수치, 윈도우 측정 절차 추가. 결정 D-041(로컬 번역 모델, 보류)
- 윈도우 담당자 PC용 테스트 묶음(`poc/windows/`, `poc/win_setup.py`, `poc/win_run.py`): 더블클릭 설치(uv·CUDA 빌드·모델 자동 다운로드, 이어 받기·sha256 검사) → 11단계 테스트(STT 2회·화자·번역 E4B/26B) → 숫자만 담은 결과 파일. 쉬운 설명서 포함. 의존성 `psutil` 추가(단계별 RAM 측정)
- 윈도우 실측: 3060 Ti 8GB(STT 2회·화자 구분), 3080 10GB(11단계 전부, 번역 E4B·26B 포함) 수치를 D-039·D-041·설계 7장에 기록. 설계 7.2 맥 chrF 샘플 순서 정정. 결정 D-044(번역 기본 Gemma 4 E4B, 26B-A4B는 선택 설치, D-041 대체) 영상 이름이 PC마다 달라(`C0003.MP4`) 시트를 못 찾던 문제를 고침(시트 클립 → 영상 이름을 `samples/`에서 찾음, 시트 읽기는 재실행마다 다시 함)
- 구조화 모델 비교 스크립트(`poc/structure.py`, `poc/struct_eval.py`): STT 구간·화자 → llama-server로 rows·무시 목록, 구간 ID 검증·오류 알려 재시도, 문장 조각 분할 선택(`KOJA_SPLIT`). 시트 행 재현율·시간·행 경계·일본어 질문·무시·검증·처리 시간·GPU 메모리. 설계 7.3에 Gemma 4 E4B·Qwen3.5-9B 수치. `translate.Server`에 컨텍스트 길이 인자. 결정 D-045(한국어 후보가 있는 구간은 일본어 질문 행과 한국어 행에 함께 쓸 수 있음, 설계 2장·AGENTS.md 절대 규칙 1·spec-reviewer 보완), D-046(구조화 기본 Gemma 4 E4B, 설계 6장)
- 설계 4장에 시트 구성(9단계 내보내기): A タイムライン · B 話者 · C 韓国語 · D 日本語 열과 `rows` 필드 대응, 질문·플래그 표시 규칙
- 결정 D-039(로컬 STT는 whisper.cpp 내장, VAD·화자 구분은 sherpa-onnx), D-040(STT 2회 방식, 행 시각은 단어 시간). 설계 7.1에 PoC 수치 요약
- `koja.engine` 단계 엔진 계약(`Engine`, `Transcriber`, `Diarizer`, `LlmClient`, `FrameReader`)과 순차 파이프라인 골격(`Pipeline`: STT → 화자 구분 → 구간에 화자 붙이기, 끝난 단계 건너뛰기, D-049)
- 단계 결과 파일 `stt.json`·`diar.json` 읽기·쓰기와 검사(`koja.core.StageStore`, D-048). `project.json`에 `ignoredSegIds`, STT 구간 단어 시간 `words`·한국어 후보 `ko` 선택 항목 추가. 옛 파일은 그대로 읽는다(D-048)
- `koja.runtime` 공통 인프라: OS별 데이터·모델 경로(`AppPaths`), Hugging Face 모델 다운로드·Range 이어 받기·취소·SHA-256 검증·원자적 이동(`ModelStore`, D-050), `whisper-server`/`llama-server` 공용 로컬 HTTP 서버 수명주기(`LocalServer`: 동적 포트·프록시 우회·헬스체크·프로세스 트리 정리, D-051)와 단위 테스트
- 설치파일에 whisper.cpp b5907 `whisper-server` 번들: `scripts/bundle_whisper.sh`(맥 Metal 정적 소스 빌드, 윈도우 공식 CUDA 12.4 빌드, SHA-256·링크·실행 검사, 번들 폴더 안 고지 파일), CI 캐시와 설치파일 안 확인. 윈도우 CUDA 런타임 DLL은 `<설치 폴더>/cuda/`에 두고 llama-server와 공유(D-059, D-060)
- 로컬 STT 2회 방식 `WhisperTranscriber`(`koja.engine.whisper`): VAD 구간별 자동 언어 전사 + 비한국어 구간 한국어 재전사(`ko` 후보), 단어 시간 파싱, `stt.json` 스키마 결과. 서버 실행·모델 명세는 `koja.runtime.WhisperServer`(D-061)
- 구글 로그인(`koja.export.GoogleAuth`): OAuth Desktop 루프백(127.0.0.1) + PKCE, 스코프 `drive.file`, 클라이언트는 환경 변수(D-058). 리프레시 토큰은 `koja.runtime.SecretStore`(맥 Keychain / 윈도우 DPAPI, D-056)에 저장. `drive.file` 폴더 확인용 `./gradlew oauthPoc`. 실측 결과 사용자가 고른 기존 폴더(내 드라이브)에도 시트 생성 가능(D-057)
- `prompt-engineer` 프로젝트 에이전트 추가(`.agents/agents/prompt-engineer.md`, D-015) 및 도구별 동기화 생성물, `AGENTS.md` 에이전트 표 갱신
- M3 구조화 스펙 확정 및 재측정(`poc/structure.py`, `poc/struct_eval.py`, `poc/README.md`, 설계 4·7.3·9장): 1단계 영상 유형·화자 역할 분석 + 2단계 구간 1:1 평탄 고정 순서 JSON 스키마·과병합 방지·기본 플래그 보강(D-053), 1차 언어 인식 문장·화자·한국어 절 분할(`clause`) 및 기본 VAD 유지(D-054), 최대 24구간·3분·앞뒤 6구간(30초)·8K 컨텍스트(D-055). Gemma 4 E4B 검증 1회 통과 100%(42/42·51/51), 대체 청크 0 달성
- `llama-server` 번들 준비 스크립트(`scripts/bundle_llama.sh`: `b12655` 고정·SHA-256·`LICENSE`/`NOTICE.txt`, `koja.runtime.LlamaServer`, D-065; jpackage·CI·CUDA DLL 공유 연결은 W2-2b 병합 후 후속 PR)와 로컬 `LlmClient` 구현(`LlamaServerClient`, `LlamaChatProtocol`, `LlamaModel`: OpenAI 호환 API·JSON 스키마 강제·`--reasoning off`·`-ngl auto`·8K 컨텍스트·Gemma 4 E4B 기본/26B 선택·OOM/컨텍스트 초과 분류·일시 오류 재시도, D-066·D-067) 및 단위 테스트
- `sherpa-onnx` Java 2.0.3 연동(`app/build.gradle.kts`, `module-info.java`, `koja.engine`): GitHub Releases SHA-256 검증·빌드 시 `module-info.class` 주입·`sherpa-native` jpackage 번들·JPMS 네이티브 로딩 검증(`verifyModuleNativeLoad`, D-062). 로컬 Silero VAD(`Vad`, 기본 VAD 유지 D-063)와 CAM++ 화자 구분(`SherpaDiarizer`, 군집 기준값 `0.90` D-064), `ModelStore` 모델 명세(`SherpaModels`), 순수 Java 16kHz WAV 리더(`WavAudio`), `AppPaths.bundledDirectory` 및 단위 테스트 추가
- 설치파일에 `llama-server`(`b12655`) 번들·CI·jpackage 연결 및 윈도우 공유 `cuda/` 통합(`scripts/bundle_llama.sh`, `koja.runtime.LlamaServer`, `app/build.gradle.kts`, `.github/workflows/build.yml`): `bundle_llama.sh` 2인자(`OUT`, `CUDA_OUT`) 구조로 윈도우 CUDA 런타임 DLL 중복 제거 및 기존 `cuda/` 재사용, `LlamaServer.processEnvironment`의 윈도우 형제 `cuda/` 대소문자 보존 `PATH` 전치, CI 캐시 분리 및 `.dmg`/`.msi` 안 `llama/llama-server`·고지 검사 추가(D-069). 통합 `.msi` 윈도우 일괄 실기 확인 일정 기록(D-068)

### 변경
- 2·3차 재리뷰는 직전 리뷰 대상 커밋 이후 수정분만 보고(`review-base/<PR번호>` 브랜치를 `--base`로), 리뷰 중에는 `develop`을 병합하지 않음(D-086)
- 작업 분배를 Antigravity Gemini 4 Neon에서 Claude Code Sonnet 허브로 옮기고 모델별 역할을 다시 나눔: 기획·규칙 관련 큰 작업은 Opus, 그 외 큰 작업은 Antigravity Orchestrator(Carbon), 중간 구현은 Orchestrator(Neon), 문서는 Neon, 보일러플레이트·의존성 올리기는 Hydrogen(추론 high 이상), 파트너 모델은 비상용. 작업 하나는 워커 하나가 코드·테스트·문서·PR까지. 리뷰는 Antigravity를 빼고 Codex 중심으로(D-085)
- 구현·리뷰 흐름 정돈(`AGENTS.md`, D-084, D-083 대체): 구현 전 설계·결정·인접 코드·불변식 사전 숙지 및 엣지 케이스 정리 의무 추가, PR 전 자가 점검·교차 모델 리뷰 분산 유지, 리뷰 상한을 최대 3회(보통 1~2회 종료, 2차 추가 수정 시 3차 최종 확인)로 조정
- 코드 리뷰 흐름 효율화(`AGENTS.md`, D-083): 리뷰 최대 2회 상한(1차 본리뷰 P1 일괄 수정 → 2차 수정 커밋 `git show` 회귀 확인, 새 P1 치명 버그만 1회 예외), 기본 리뷰어를 Codex 단일에서 교차 모델(Claude Code ↔ Antigravity Gemini, Codex → Claude Code; Codex는 고위험 PR·여유 시 선택)로 분산, draft PR 전 `spec-reviewer`·`cross-platform-checker` 자가 점검·경계 테스트 추가
- 윈도우 `.msi`를 사용자별 설치(`--win-per-user-install`, 기본 `%LOCALAPPDATA%\koja-app`, 폴더 선택 유지)로 바꾸고 whisper·llama·cuda를 빼 1,151MB에서 98.7MB로 줄임. 받은 모델·엔진은 설치 폴더 밖(기본 `%LOCALAPPDATA%\koja`, `<폴더>\app`에 설치하면 `<폴더>`)에 둬 제거·업그레이드 때 지워지지 않게 한다(D-076, D-077)
- whisper-server·llama-server 탐색 순서: 번들 → 환경 변수 → 받아 둔 `engines/` → PATH(D-078)
- `Pipeline.withSpeakers`: STT 구간에 단어 시간(`words`)이 있으면 단어 구간 합집합과 화자 턴의 겹침을 먼저 계산하고, 없거나 겹침이 0이면 전체 구간으로 폴백하도록 개선(D-064)
- 윈도우 실기 확인은 데스크톱 한 대로 충분(D-043). AGENTS.md 크로스 플랫폼 규칙
- 설계 4단계를 "ja 구간 일본어 재전사"에서 "비한국어 구간 한국어 재전사"로, 행 `startMs`를 첫 단어 시간으로 바꿈(D-040). D-006(보류)을 D-039로 대체
- 라이선스를 두지 않기로 함(개인용, D-029). D-021(보류)을 대체
- 잡담 구간은 행으로 만들지 않고 무시 목록에 넣도록 절대 규칙 1을 고침(D-030). spec-reviewer 검증 문구도 같이 고침
- 인터뷰 영상은 질문자·답변자 발언만 행으로 남기고 통역·잡담은 무시(D-031, D-030 대체)
- 목적을 편집용 초벌 기록으로 명시: 빠짐없음·시간 정확도 우선, 정제는 추천까지만(D-032). 설계 1·2장, README
- 무시한 구간은 검수 화면에서 접어 두고 되살릴 수 있게(D-033, M3에서 구현)
- 사용 범위를 팀 내부 배포에서 개인 사용으로 바꿈(D-034, D-001 대체)
- .gitignore: samples/ 밖에 둔 영상·오디오 파일(mp4, mov, mkv, mxf, m4v, wav)도 제외
- 브랜치 흐름: `develop`(기본)으로 작업 PR을 squash, 릴리스는 `develop` → `main` merge commit(D-026). CI가 `develop` 푸시에도 돈다
- `--enable-native-access`에 `javafx.media` 추가(영상 재생 시 native access 경고 제거)

### 수정
- 7단계 번역 검증 강화(D-089): `ja`에 한글이 남았거나(원문에 나온 용어집 지정 표기는 예외) 원문에 글자가 있는데 `ja`가 문장부호뿐이면(원문이 머뭇거림 음절뿐일 때의 말줄임표·원 숫자·로마 숫자는 허용) 그 행만 불량으로 보고, 묶음 재시도 뒤에도 남으면 그 행만 하나씩 다시 묻는다(같은 묶음의 정상 번역은 재시도가 깨져도 유지). 끝까지 불량이면 `ja`를 비운다
- 내장 발로란트 용어집에 팀명 `바렐` → `VARREL` 추가(번역이 요원 이름으로 바꾸던 문제)
- 5단계 구조화에서 기호·문장부호뿐인 구간을 대사 행 대신 무시 목록에 넣음(D-088, 저장된 프로젝트는 그대로)
- 검수 화면에서 STT 구간 순서가 엇갈리는 행 병합(본문 순서가 뒤바뀜)을 막고 분리 안내 툴팁 표시
- 로컬 서버(`whisper-server`·`llama-server`) 요청을 HTTP/1.1로 고정. JDK HttpClient 기본 HTTP/2의 `Upgrade: h2c` 헤더에 cpp-httplib가 응답하지 않아 윈도우에서 STT가 타임아웃까지 멈추던 문제(`LocalServer.newLoopbackHttpClient`)
- 모델 다운로드 본문 수신 시간 초과가 파일 열기·쓰기 시간까지 세던 문제(윈도우 실기 `ModelStoreTest` 실패). read()에서 막힌 시간만 잰다

### 삭제
- PoC의 선택 의존성 `torch`(qwen-asr, pyannote.audio)와 그 실행 경로(`stt.py` qwen/univa, `diar.py` pyannote). Dependabot 경고 49건(Pillow·transformers·accelerate)이 모두 여기서 나왔다(D-047)
