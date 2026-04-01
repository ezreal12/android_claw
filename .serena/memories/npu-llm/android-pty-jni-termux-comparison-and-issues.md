# Android PTY JNI Implementation: Termux Comparison & Known Issues

## Date: 2026-03-31

## Our Implementation vs Termux

### Critical Difference 1: forkpty() vs manual /dev/ptmx
- **Our code**: Uses `forkpty()` which is a convenience wrapper
- **Termux**: Manually opens `/dev/ptmx` with `O_RDWR | O_CLOEXEC`, then `fork()`, then `setsid()`, then opens slave PTY device
- Termux approach is more robust because it:
  - Sets `O_CLOEXEC` on master fd
  - Explicitly calls `setsid()` to create new session
  - Explicitly opens the slave device and does `dup2()` for stdin/stdout/stderr
  - Closes ALL extra file descriptors (iterates `/proc/self/fd`)
  - Calls `clearenv()` before setting new env
  - Unblocks all signals with `sigprocmask(SIG_UNBLOCK, ...)`

### Critical Difference 2: Missing PID return
- **Our code**: Returns only `ptm` (master fd), NO way to get child PID
- **Termux**: Returns `ptm` AND passes PID back via `int[] processIdArray` parameter
- Without PID, we cannot call `waitFor()` or properly manage the child process

### Critical Difference 3: Signal handling
- **Termux child process**: Unblocks all signals after fork (Android Java process may block signals)
- **Our code**: Does NOT unblock signals, which can cause the child shell to misbehave

### Critical Difference 4: File descriptor cleanup
- **Termux child**: Iterates `/proc/self/fd` and closes all fds > 2 (except self_dir_fd)
- **Our code**: Does NOT close extra fds, leaving potentially hundreds of Java process fds open in child

### Critical Difference 5: Environment handling
- **Termux child**: Calls `clearenv()` before setting new environment
- **Our code**: Uses `putenv()` which ADDS to existing environment, doesn't replace it

## FileDescriptor Reflection Approach
- Both our code and Termux use the same reflection approach: `FileDescriptor.class.getDeclaredField("descriptor")`
- Termux also has fallback for desktop Java: tries "fd" field if "descriptor" not found
- This field is on the Android greylist (unsupported but not blocked)
- As of Android 16 (API 36), it still works but could break in future versions
- Termux calls `System.exit(1)` if reflection fails -- it's that critical

## SharedFlow + collectAsState Issue
- `collectAsState()` converts a Flow to Compose State, but only holds the LATEST value
- For `SharedFlow`, if multiple emissions happen between recompositions, intermediate values ARE DROPPED
- Our terminal uses `MutableSharedFlow(replay=100, extraBufferCapacity=1000)` which helps with buffering
- BUT `collectAsState(initial="")` only sees the latest emission when Compose recomposes
- `LaunchedEffect(latestChunk)` only fires when the State value changes -- if two identical chunks arrive, the second is lost
- The correct pattern would be to use `LaunchedEffect(Unit)` with `flow.collect {}` inside it

## Device Status (Samsung SM-S938N, Android 16, API 36)
- No PTY-related logs found in logcat (tags PtyJni, PtySession, PtyNative, SandboxManager)
- Neither ubuntu-rootfs nor proot binary exist on device
- Fallback path (/system/bin/sh) would be used
- The native library (libnpuagent_pty.so, 38KB) IS in the APK
- The PTY session is created during AgentController.initialize() which requires model loading first
