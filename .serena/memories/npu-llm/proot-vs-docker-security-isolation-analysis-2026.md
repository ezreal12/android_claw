# PRoot vs Docker: 보안 격리 수준 분석 (2026-04)

## PRoot 보안 모델
- ptrace 기반 시스콜 인터셉트: 파일시스템 경로 재매핑만 수행
- 실제 격리 없음: 호스트 커널 공유, 네트워크 격리 없음, PID 네임스페이스 없음
- -0 (fake root): getuid() 호출 시 0 반환하도록 위조, 실제 권한 없음
- /dev, /proc, /sys 바인드 마운트: 호스트의 장치/프로세스/시스템 정보에 직접 접근 가능

## Docker 보안 모델
- Linux namespace 격리: PID, NET, MNT, UTS, IPC, USER 네임스페이스 분리
- cgroups: 리소스 제한 (CPU, 메모리, I/O)
- seccomp: 시스콜 필터링 (300+ 중 ~44개 차단)
- AppArmor/SELinux: MAC 정책 적용
- 기본 capability 제한: CAP_SYS_ADMIN 등 위험 capability 제거

## PRoot의 알려진 보안 문제
1. Sysdig BYOF 공격 (2022): 공격자가 PRoot으로 악성 파일시스템을 마운트, XMRig 크립토마이너 배포
2. ptrace 기반이므로 성능 오버헤드 10-15% (I/O), 보안 격리는 전혀 없음
3. 네트워크 접근 완전 개방 (호스트 네트워크 스택 공유)
4. /proc 바인드로 호스트 프로세스 정보 노출
5. Android에서 일부 OEM (OPPO/Realme)이 proot 프로세스를 보안 위험으로 간주하여 강제 종료

## Android 특수 고려사항
- 앱 샌드박스: 각 앱에 고유 UID, SELinux 정책 적용
- proot 내 프로세스도 앱의 UID로 실행 → 앱 데이터 디렉토리 밖 접근 제한
- 다른 앱 데이터 직접 접근 불가 (Android DAC + SELinux)
- 하지만 /proc, /dev 바인드로 시스템 정보 수집 가능

## 출처
- Sysdig: proot BYOF cryptomining (2022-12)
- BleepingComputer: Hackers hijack Linux devices using PRoot
- SitePoint: Hardened Mobile Dev - Termux Docker Guide
- Northflank: Container isolation blog
- Reddit r/termux: proot security discussions
