# Circle-to-Search Trigger (OpdCTS) 사용 가이드

현재 문서는 **OpdCTS 0.5.2 (버전 코드 42)** 기준입니다. 패키지는 `dev.padhelper.fastcts`, 검증 대상은 **OPPO Pad Mini OPD2515 / ColorOS 17 CN / Android 17**입니다. 루팅과 부트로더 해제는 필요하지 않습니다.

최초 설치와 ADB 원클릭 설정은 [README.md](./README.md)를, 단계별 수동 설정은 [HOW TO SETUP(MANUAL).md](./HOW%20TO%20SETUP%28MANUAL%29.md)를 참고해 주세요.

## 1. 설치와 준비물

- 배포 파일: `Circle-to-Search-Trigger-0.5.2.apk` 및 `.apk.sha256` (GitHub Releases)
- **필수**: Google 앱(`com.google.android.googlequicksearchbox`) 설치 후 기본 디지털 어시스턴트로 지정, 화면 텍스트·스크린샷 사용 허용
- **선택**:
  - Google Speech Recognition & Synthesis(`com.google.android.tts`) — Gemini 음성 검색
  - Shizuku(`moe.shizuku.privileged.api`) — PC 없는 최초 설정, 디블로트, 렌더링 배율, 인앱 셸, 실험적 초소형화 창
- **Breeno(`com.heytap.speechassist`)**: ColorOS 기본 하단 바 방식을 쓸 때는 삭제하지 말고 **비활성화** 상태로 두어야 합니다.
- `0.3.6`부터 MiCTS는 필요하지 않습니다(이미 설치된 경우 직접 호출 실패 시 예비 경로로만 사용).

## 2. 설정 화면 열기

앱 서랍에 **OpdCTS** 아이콘이 기본 표시됩니다(설정에서 숨김 또는 탭 동작 변경 가능).

- 앱 서랍의 **OpdCTS** 아이콘 누르기 또는 길게 누르기 → **설정**
- 빠른 설정의 **OpdCTS** 타일 길게 누르기
- 시스템 설정 → 앱 → 앱 관리 → OpdCTS → 앱 추가 설정
- 시스템 설정 → 접근성 → 다운로드한 앱 → OpdCTS → 설정

## 3. 실행 방식과 메뉴 구성

설정은 기본 **홈 / 도구 / 설정** 3개 탭으로 구성되며, **도구 → 실험적 기능**에서 **보호**·**명령어** 탭을 추가로 활성화할 수 있습니다.

| 기능 | 동작 | 필요한 준비 |
| --- | --- | --- |
| **하단 영역 인식** | 하단 중앙 투명 터치 영역을 길게 눌러 실행 (가로·세로별 크기/위치, 인식 시간 50~1000ms, 영역 통과 터치, 앱별 강제 사용 지원) | 접근성 |
| **ColorOS 기본 하단 바 · 3버튼 홈** | ColorOS 기본 제스처·애니메이션을 유지한 채 길게 눌러 실행 | 접근성, `WRITE_SECURE_SETTINGS`, `READ_LOGS`, Breeno 비활성화, 재부팅 후 기기 로그 승인 |
| **전원 버튼 길게 누르기** | Gemini Assistant(잠금 화면 호출 가능/불가 선택) 또는 원하는 Google 기능/앱 실행 | 접근성, `READ_LOGS`, 기본 어시스턴트 Google, 재부팅 후 기기 로그 승인 |
| **전원 버튼 두 번 누르기 (Power Bridge)** | 별도 Power Bridge APK를 통해 기기 로그 연결 없이 선택한 Google 기능/앱 실행 | OpdCTS Power Bridge 설치(OPPO 지갑 미설치 기기) |
| **빠른 설정 타일** | OpdCTS 켜기/끄기, Search(서클 투 서치), Assistant(Gemini), 딥 다크 모드, 켜진채 유지 | 타일 추가 |

### 주요 도구 (도구 · 보호 · 명령어 · 설정 탭)

- **Shizuku 연동 (`설정 → 연동`)**: PC 없이 태블릿에서 권한 부여 및 최초 설정 실행.
- **보호 탭 (`도구 → 실험적 기능 → '보호' 메뉴 활성화하기`)**: `개인정보 → 광고 추적`(OAID 설정 바로가기), `앱 관리 → 디블로트`(오프라인 Universal Debloat List 분류 기반 앱 일괄 비활성화·일시중지 및 복구, Shizuku 필요, 핵심 시스템 앱 보호).
- **명령어 탭 (`도구 → 실험적 기능 → '명령어' 메뉴 활성화하기`)**: Shizuku 기반 인앱 셸 패널.
- **도구 탭 (`호환성 개선` · `편의 기능` · `시스템 설정`)**: 재부팅 후 자동 복구, 하단 영역 로그 감지, 앱별 터치 영역 강제 사용, 전체화면 화면 회전, 앱별 렌더링 배율, 주사율(OPD2515), 애니메이션 배율, 시계 초, 설치기 광고 제거, 숨겨진 보안 설정 바로가기 등.
- **실험적 기능 → 지금 앱 초소형화 하기 (`도구 → 실험적 기능`)**: 전면 단독 전체화면 앱을 드래그 가능한 초소형 창으로 축소하고, 더블탭 또는 같은 동작 재실행으로 원래 화면 복원(Shizuku 및 ‘다른 앱 위에 표시’ 권한 필요).

## 4. 최초 권한 부여 (Shizuku 또는 PC ADB)

- **PC 없이 설정**: Shizuku 실행 후 OpdCTS의 **설정 → 연동 → Shizuku 연동**을 진행합니다.
- **PC ADB 설정**: [README.md](./README.md#6-adb-원클릭-설정)의 원클릭 스크립트를 사용하거나, 아래 권한만 직접 부여할 수 있습니다.

```powershell
adb shell pm grant --user 0 dev.padhelper.fastcts android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant --user 0 dev.padhelper.fastcts android.permission.READ_LOGS
```

권한 자체는 재부팅 후에도 유지되지만, Android 정책상 기기 로그를 사용하는 기능(기본 하단 바·전원 길게 누르기)은 **재부팅 후 첫 잠금 해제 시 기기 로그 접근을 한 번 승인**해야 합니다.

## 5. 제거 전 복원

앱을 삭제하기 전에 **설정 → 초기화 → 앱 삭제 전 되돌리기**를 실행해 앱이 변경한 제스처·화면 회전·전원 버튼 설정을 복구한 뒤 제거해 주세요. 이미 삭제한 경우의 ADB 복원 명령은 [README.md](./README.md#8-제거-및-시스템-설정-복원)를 참고하세요.
