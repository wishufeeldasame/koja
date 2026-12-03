# koja

게임 인터뷰·리뷰 영상의 한국어 대사를 타임라인·화자와 함께 받아 적고, 일본어로 번역해 Google 시트로 정리하는 데스크톱 앱.

영상 편집자가 시트에서 문장을 복사해 한국어·일본어 자막에 바로 쓰는 것이 목표다.

사람이 영상을 처음부터 끝까지 보며 받아 적던 초기 작업을 줄이는 **초벌 기록** 도구다. 발언을 빠짐없이 기록하는 것이 먼저이고, 무엇을 쓸지 고르고 다듬는 일은 편집자가 앱에서 한다.

> **상태: M2·M3 완료(윈도우 CUDA 실기 확인 남음).** 영상을 가져오면 로컬에서 음성 인식·화자 구분·5단계 구조화·7단계 번역(LLM + 게임 용어집)을 돌려 검수 화면에 띄운다. 진행 상황은 [로드맵](#로드맵)을 본다.

## 하는 일

1. 영상 파일 하나를 불러온다.
2. 한국어 발화를 받아 적는다. 발화 시작 시각(`분:초`)과 화자도 함께 기록한다.
3. 영상 유형을 판별해 행을 구성한다.
   - 일본인 인터뷰어: 일본어 질문은 별도 질문 영역에 둔다
   - 한국인 인터뷰어: 질문을 일반 행으로 두고 노란색으로 표시한다
   - 자유 발언형: 질문/답변 구조를 만들지 않는다
4. 일본어로 번역한다. 발로란트 용어집을 반영한다.
5. 화자를 확인할 수 없거나 내용이 들리지 않는 행에 검수 표시를 단다.
6. 앱 화면에서 영상과 대사 표를 나란히 놓고 검수한다. 행을 누르면 그 시점으로 이동한다.
7. Google 시트로 내보낸다. 열은 タイムライン / 話者 / 韓国語 / 日本語.


## 지원 환경

| OS | 확인 대상 장비 | 로컬 AI 가속 |
|---|---|---|
| Windows 10/11 x64 | Ryzen 7 5800X3D + RTX 3060 Ti 8GB / RTX 3080 10GB, RAM 32GB 이상 | CUDA |
| macOS 13.3 이상 (Apple Silicon) | M5 Pro 24GB | Metal |

AI 단계(음성 인식, 화자 구분, 구조화·번역, 화면 분석)마다 **로컬** 또는 **외부 API**를 고를 수 있게 만든다. 로컬을 먼저 구현한다.

## 구조

```
JavaFX 앱
 ├─ 가져오기  ffmpeg → 오디오(16kHz) + 검수용 MP4
 ├─ STT       whisper.cpp whisper-server (내장) / 외부 API
 ├─ 화자 구분  sherpa-onnx (앱 안, CPU) / 외부 API
 ├─ 구조화·번역 llama.cpp llama-server (내장) / 외부 LLM
 ├─ 검수 화면  영상 + 편집 가능한 표
 └─ 내보내기   Google Sheets API (사용자 구글 계정 OAuth)
```

핵심 원칙: 타임라인과 한국어 원문은 음성 인식 결과에서만 나온다. LLM은 시간이나 원문을 만들지 않고, 구간을 묶고 분류하고 번역만 한다.

자세한 설계: [docs/설계.md](docs/설계.md) · 결정과 이유: [docs/결정기록.md](docs/결정기록.md) · 변경 이력: [CHANGELOG.md](CHANGELOG.md)

## 기술스택

- Java 25 LTS · JavaFX · Gradle · jpackage (.msi / .dmg)
- ffmpeg, sherpa-onnx(VAD·화자 구분) 내장. llama.cpp `llama-server`, whisper.cpp `whisper-server`는 맥은 내장, 윈도우는 처음 실행할 때 받는다
- Google Sheets API v4, OAuth Desktop (`drive.file` 스코프)
- 빌드: GitHub Actions에서 Windows·macOS 각각 빌드

## 개발

맥에서 개발한다. 윈도우 CUDA 경로는 맥에서 테스트할 수 없으므로 윈도우 실기에서 확인한다.

```bash
./gradlew run
```

설치파일은 CI가 맥·윈도우에서 만들어 실행 결과의 아티팩트(`koja-macOS`, `koja-Windows`, 14일 보관)로 올린다. 직접 만들려면 `scripts/bundle_ffmpeg.sh`로 LGPL ffmpeg를(맥은 `scripts/bundle_whisper.sh`로 whisper-server, `scripts/bundle_llama.sh`로 llama-server도) 준비한 뒤 `./gradlew jpackage`(현재 OS용, 결과는 `app/build/jpackage/`). 맥 `.dmg`에는 LGPL ffmpeg, whisper.cpp `whisper-server`, llama.cpp `llama-server`(macOS 13.3 이상 Metal), `sherpa-onnx` 네이티브와 각각의 고지 파일이 들어 있다. 윈도우 `.msi`에는 ffmpeg와 sherpa-onnx만 들어 있고, whisper-server·llama-server·NVIDIA CUDA 런타임(CUDA 12.4, 약 1.09GB)은 처음 전사할 때 공식 릴리스에서 받는다.

윈도우 `.msi`는 관리자 권한 없이 사용자별로 설치한다(기본 `%LOCALAPPDATA%\koja-app`). 받은 모델(`models\`)과 엔진(`engines\`)은 설치 폴더 밖 `%LOCALAPPDATA%\koja`에 쌓여 업그레이드해도 남는다. 다른 드라이브에 한 폴더로 모으려면 설치 창에서 `F:\koja\app`처럼 끝 폴더 이름을 `app`으로 고른다. 그러면 받은 파일이 `F:\koja`에 쌓인다. 제어판에서 제거해도 받은 파일은 남으므로 그 폴더를 직접 지운다. 이전 `C:\Program Files\koja` 설치본은 먼저 제거한다. 맥은 `~/Library/Application Support/koja`에 받는다. 환경 변수 `KOJA_DATA_DIR`로 이 폴더를 바꿀 수 있다. 서명하지 않은 설치파일이라 처음 열 때 OS 경고가 뜬다.

가져오기가 끝나면 바로 전사·화자 구분·구조화·번역을 돌린다. 처음 한 번은 로컬 모델 5개(기본 약 6.6GB: whisper large-v3-turbo·Silero VAD·pyannote 분할·CAM++ 약 1.7GB + 구조화·번역 LLM Gemma 4 E4B 약 5.0GB, 설정에서 26B 선택 가능)와 윈도우 엔진(whisper·cuda·llama 약 1.09GB)을 받을지 묻고 데이터 폴더의 `models/`·`engines/`에 받는다. 취소하거나 실패하면 **처리 → 전사·화자 구분·구조화·번역 실행**(Ctrl/Cmd+R)으로 끝난 단계 다음부터 이어 한다. 로컬 LLM 모델과 게임 용어집은 **파일 → 설정…**(Ctrl/Cmd+,)에서 바꾼다. 개발 중 `whisper-server`·`llama-server`는 번들, `KOJA_WHISPER_SERVER`·`KOJA_LLAMA_SERVER`, 받아 둔 `engines/`, `PATH` 순서로 찾는다.

가져오기에는 ffmpeg가 필요하다. 개발 중에는 `PATH`의 `ffmpeg`를 쓰고, 다른 것을 쓰려면 환경 변수 `KOJA_FFMPEG`에 경로를 준다. 설치판에는 LGPL 빌드를 넣을 예정이다(D-037).

JDK 17 이상이 있으면 된다. JDK 25는 첫 빌드 때 Gradle이 받아 온다(인터넷 연결 필요). 나머지 명령은 [AGENTS.md](AGENTS.md#빌드실행테스트).

작업 규칙: [AGENTS.md](AGENTS.md). Claude Code, Codex, OpenCode/oh-my-opencode, Antigravity 모두 이 파일을 읽는다.

### 샘플 데이터

평가용 영상과 정답 시트는 `samples/`에 두고 **커밋하지 않는다**.

## 로드맵

| 단계 | 내용 | 상태 |
|---|---|---|
| M0 | 로컬 STT·화자 구분·번역 모델 비교 PoC | 완료. STT·화자 구분 결정(D-039), 번역 기본 Gemma 4 E4B(D-044), 윈도우 3060 Ti·3080 실측 |
| M1 | 앱 뼈대: 가져오기, 검수 화면, 프로젝트 저장, 설치파일 CI | 진행 중 |
| M2 | 로컬 STT·화자 구분 연결 | 완료. 가져오기 → VAD·2회 방식 STT → 화자 구분 → 구간 1개 = 행 1개(D-071), 진행·취소·모델 첫 다운로드 안내(D-072) |
| M3 | llama-server 관리, 구조화·번역 | 완료 (llama-server·5단계 구조화·7단계 번역·용어집·검수 화면 확장·설정 UI 연결, 윈도우 CUDA 실기 확인 남음) |
| M4 | 화면 속 이름 자막으로 화자 이름 채우기 | 예정 |
| M5 | Google 시트 내보내기 | 예정 (참고 이미지 필요) |
| M6 | 외부 API 어댑터 | 예정 |

범위 밖(나중에 옵션): 일본어 발화의 한국어 번역, 발로란트 외 게임 용어집.
