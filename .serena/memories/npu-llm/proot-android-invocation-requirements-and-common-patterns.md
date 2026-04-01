# PRoot Android Invocation Requirements & Common Patterns

## Minimum Required Arguments
PRoot requires at minimum the `-r` (or `--rootfs`) argument to specify the guest root filesystem.
Without `-r`, proot tries to use `/` as rootfs which on Android is useless.

### Correct minimal invocation:
```
proot -r /path/to/rootfs /bin/bash --login
```

### Full production invocation (from termux proot-distro):
```bash
proot \
  --rootfs="/path/to/installed-rootfs/distro_name" \
  --root-id \           # -0: virtualize root user ID
  --cwd=/root \         # -w: set working directory
  --link2symlink \      # -L: fix package manager issues
  --kill-on-exit \
  --kernel-release="5.4.0" \
  --bind=/dev \
  --bind="/dev/urandom:/dev/random" \
  --bind=/proc \
  --bind="/proc/self/fd:/dev/fd" \
  --bind="/proc/self/fd/0:/dev/stdin" \
  --bind="/proc/self/fd/1:/dev/stdout" \
  --bind="/proc/self/fd/2:/dev/stderr" \
  --bind=/sys \
  /usr/bin/env -i \
  HOME=/root \
  PATH=/usr/local/sbin:/usr/local/bin:/bin:/usr/bin:/sbin:/usr/sbin \
  TERM=xterm-256color \
  LANG=en_US.UTF-8 \
  /bin/bash --login
```

### Simplified but functional invocation for Android app:
```bash
proot \
  -0 \
  -r /path/to/ubuntu-rootfs \
  -b /dev \
  -b /proc \
  -b /sys \
  -w /root \
  -L \
  /bin/bash --login
```

## Key Flags:
- `-r PATH` / `--rootfs=PATH`: Guest rootfs (REQUIRED)
- `-0` / `--root-id`: Fake root privileges
- `-b PATH` / `--bind=PATH`: Mount bind directories
- `-w PATH` / `--cwd=PATH`: Working directory inside rootfs
- `-L` / `--link2symlink`: Needed for package managers

## Common Error:
Running `proot` without `-r`:
- `proot error: execve("/bin/sh"): No such file or directory`
- Tries to find /bin/sh relative to host root, fails on Android

## In Android App Context:
- PRoot binary must be bundled as asset or in jniLibs
- Must be architecture-specific (arm64-v8a)
- Must be extracted and made executable (chmod +x)
- Must have rootfs tarball downloaded and extracted
- Environment: set PROOT_TMP_DIR to writable directory

## execvp Behavior:
If proot binary does not exist at the specified path:
- execvp() returns -1 with errno=ENOENT
- Child process calls _exit(127)
- Parent's forkpty() already returned success (pid > 0)
- Parent gets valid PTY fd
- PTY read will return EOF (0 bytes) almost immediately
- No error message is sent to the PTY - the child dies silently
