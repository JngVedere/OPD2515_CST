# OpdCTS (Circle-to-Search Trigger) 0.5.2 개발 안내

Android 앱 `dev.padhelper.fastcts`, 버전 **0.5.2 / 코드 42**입니다. 검증 대상은 OPD2515 / ColorOS 17 CN / Android 17이며 Gradle 없이 `Build.ps1`로 빌드합니다. 사용자 설치·사용 안내는 [README.md](../../README.md)와 [HOW TO USE.MD](../../HOW%20TO%20USE.MD)를 참고하세요.

## 아키텍처 개요

| 경로 / 기능 | 구현 파일 | 요약 |
| --- | --- | --- |
| 하단 터치 영역 & 제스처 | `BarService.java`, `BarGesture.java`, `TouchArea.java`, `SwipeTrace.java` | `TYPE_ACCESSIBILITY_OVERLAY`(접근성 이벤트 미구독), 가로/세로 독립 영역, 통과 터치, 앱별 강제 적용 |
| ColorOS 기본 바·3버튼 홈·전원 길게 | `LogSession.java`, `LogTrigger.java`, `LogAccessActivity.java` | 앱 UID 단일 `logdr` SOCK_SEQPACKET 소켓(`stream lids=3 tail=1`), UID 1000·system 버퍼 정확 매칭, 원본 로그 비저장 |
| CTS / Gemini / Google 기능 | `CtsSession.java`, `GeminiSession.java`, `GoogleAction.java`, `VoiceRepair.java`, `MainActivity.java` | HiddenApiBypass 기반 `IVoiceInteractionManagerService.showSessionFromSession` 직접 호출(MiCTS는 폴백), Google 음성 재연결·예열 |
| 전원 두 번 누르기 (Power Bridge) | `PowerDoubleActivity.java`, `PowerButton.java` | 서명 고정 Power Bridge(`com.heytap.tas`) `shareIdentity` 전달(로그 불필요). 구 `PowerButton`은 복구 전용 |
| Shizuku · 셸 · 디블로트 · 배율 | `ShizukuSetup.java`, `SysOptGuideActivity.java`, `ShellPanel.java`, `ShellSession.java`, `ShellHistory.java`, `Debloat.java`, `DebloatJournal.java`, `RenderScale.java` | Shizuku 연동 최초 설정, 플로팅 시스템 최적화 가이드, 인앱 셸, 오프라인 UDL 기반 비활성화/일시중지 및 중단 복구 저널, AOSP 앱별 렌더링 배율 |
| 실험적 초소형화 창 | `MiniWindow.java` | 전면 단독 전체화면 태스크를 `VirtualDisplay` + `am display move-stack`으로 이동해 `TextureView` 오버레이로 표시, 드래그·더블탭/재실행 복원 |
| UI · 복구 · 알림 · 업데이트 · 타일 | `SetupActivity.java`, `SettingsHostActivity.java`, `TouchAppsActivity.java`, `Tweaks.java`, `BootRecovery.java`, `BootReceiver.java`, `StatusPolicy.java`, `Alerts.java`, `AppUpdate.java`, `DrawerActivity.java`, `BarTile.java`, `LaunchTile.java`, `DimTile.java`, `KeepAwakeTile.java`, `KeepAwakeService.java`, `SetupCommandActivity.java` | 홈/도구/설정(+선택 보호/명령어) 탭, 부팅당 최대 2회 접근성 복구, 종료 원인(`o-kill`) 분류, 라이브 알림, GitHub SHA-256 검증 업데이트, 타일 5종 |

## 권한 (`AndroidManifest.xml`, 16개)

- 부팅·백그라운드: `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
- 설정·로그: `WRITE_SECURE_SETTINGS`, `READ_LOGS`
- 오버레이·화면 유지: `SYSTEM_ALERT_WINDOW`(전체화면 회전 감지, 실험적 초소형화 창, 실험적 무접근성 모드), `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`(`KeepAwakeService` 켜진채 유지 타일 전용)
- 알림·업데이트: `POST_NOTIFICATIONS`, `POST_PROMOTED_NOTIFICATIONS`, `INTERNET`, `REQUEST_INSTALL_PACKAGES`
- 앱 목록·연동: `QUERY_ALL_PACKAGES`, `com.android.permission.GET_INSTALLED_APPS`, `moe.shizuku.manager.permission.API_V23`, `oplus.permission.settings.LAUNCH_FOR_EXPORT`

`Build.ps1`은 허용 목록 외 권한 추가를 차단하고, 런처 진입점은 `.DrawerLaunch` 별칭 하나만 허용합니다.

## 빌드 · 테스트 · 배포

JDK 21과 Android SDK `android-37.0`(기본 `%LOCALAPPDATA%/Android/Sdk`, `-Sdk`로 지정 가능)이 필요합니다. 의존성(AndroidHiddenApiBypass 6.1, Shizuku 13.1.5)은 `Build.ps1`이 SHA-256을 고정 검증해 `build/deps/`에 캐시합니다.

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\micts\fast-launch\Build.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Test-AndroidRecovery.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Test-NativeBar.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Test-DebloatAndMini.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Test-Release.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\Build-Release.ps1
```

검증된 후보 APK만 `MiCTS-Quick.apk`로 교체하고 루트 `App-Release.json`을 갱신합니다. `build/keys/`와 개인 기기 기록은 Git 및 배포에서 제외됩니다.

참고 프로젝트: [ColorGoogle](https://github.com/joeyandu/ColorGoogle), [MiCTS](https://github.com/parallelcc/MiCTS), [MindTrigger Assist](https://github.com/evokermc098-coder/MindTriggerAssist), [Universal Debloat List](https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation) (세부 고지는 루트 [NOTICE](../../NOTICE) 참고).
