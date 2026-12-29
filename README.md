# TS/JS Builder with Bun — accessible Android app

A fully screen-reader-accessible Android app to write, run, bundle, and compile TypeScript/JavaScript with [Bun](https://bun.sh), directly on an Android phone — no PC required.

Built by **Natan Moterle Miola**, a blind Android developer from Brazil who builds everything on his phone with a screen reader.

Interface in **English, Portuguese, and Spanish**, following the phone language. Every control is a large, text-labelled button, status changes are announced in a live region, and terminal output is read line by line, numbered — the way a blind developer actually reads a terminal.

## What it does

- Installs a Linux environment on the phone (Termux bootstrap via PRoot) and installs **Bun 1.5.0** from the official Termux package repository (about 80 MB, needs internet once).
- Write code in the app, import a `.ts`/`.js` file, or load a TypeScript example.
- **Run with Bun** (`bun run`).
- **Compile a standalone executable** (`bun build --compile`) for:
  - this phone (Android, arm64),
  - Linux PC (x64),
  - Windows PC (x64, `.exe`),
  - Mac Apple Silicon (arm64),
  - or all three PC targets at once.
- Export executables to `Downloads/ConstrutorTSJS`, visible in the file manager.
- Build a bundled JavaScript file.
- Run the phone's compiled executable.
- Stop a running process and clear the output.

## Tested on a real phone

Tested by the author on a **Samsung Galaxy A31 (2020, 4 GB RAM)** with the Jieshuo screen reader:

- the Linux environment installed and reported `AMBIENTE_OK`;
- the TypeScript example ran with Bun;
- `bun build --compile` produced a standalone **87 MB executable on the phone itself** in about 1.5 seconds.

Honest status: version 1.3 added PC cross-compilation (Linux/Windows/Mac) and export to Downloads; those paths were built and unit-tested but had not yet been re-tested on the author's phone when this repository was published. The first compile for a PC target downloads that system's Bun and needs internet; each executable is about 87 MB.

## Install

**[Download the APK (version 1.3, 6.7 MB)](https://drive.google.com/uc?id=1zuYicWOYMNlJ3MFpIoXJTQ7wv5B5PLa2&export=download)** — public Google Drive link, no account needed ([view on Drive](https://drive.google.com/file/d/1zuYicWOYMNlJ3MFpIoXJTQ7wv5B5PLa2/view?usp=drivesdk)). Install it (Android may ask you to allow installing from your browser/file manager). Then open the app and tap **Install Linux environment with Bun**.

Package: `com.natam.construtortsjs` · Version 1.3 · APK SHA-256: `420df9e5d74c16a4cfe8656672c88a4eb8e4bda37d05f2f66a38dd9c48ab5bed`

## Build from source

Requirements: JDK 17, Android SDK (compileSdk 34), Gradle 8.7 / Android Gradle Plugin 8.4.2, Kotlin 1.9.24.

```bash
./gradlew assembleRelease
```

Notes:

- `targetSdk` is intentionally 28, like Termux, so the app can execute the downloaded Linux bootstrap binaries.
- Release signing is optional and local: if a `release.properties` file exists in the project root it is used; otherwise the release build is unsigned. **No signing key or password is included in this repository** — use your own.
- The Gradle wrapper JAR is a binary and is not included in this snapshot; generate it with `gradle wrapper` or open the project in Android Studio.

## How it works

The app downloads the official Termux bootstrap, extracts it into its private storage, and runs it through PRoot with the loader and virtual paths Termux binaries expect (`PROOT_LOADER`, a private rootfs, and binds for `/system`, `/apex`, `/linkerconfig`, etc.). Bun itself is installed with `pkg install bun` from the official Termux repository — nothing is repackaged.

## Credits

- [Bun](https://github.com/oven-sh/bun) — MIT License. Thank you, Bun team: a single fast binary made this possible.
- [Termux](https://termux.dev) bootstrap and packages.
- [PRoot](https://proot-me.github.io).

No ads.
