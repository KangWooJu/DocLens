## Java runtime (release assets, not in this jar)

DocLens Java runtime, a jlink image built from Eclipse Temurin™ 21.0.13.1+2 by Eclipse Adoptium. It is not an official Eclipse Temurin binary and is not endorsed by the Eclipse Foundation.

The release assets `doclens-runtime-<version>-<platform>.tar.gz` for macOS (arm64) and Linux (x64 and arm64) are jlink images of the Eclipse Temurin build below, licensed under the GNU General Public License, version 2, with the Classpath Exception. Each archive keeps the upstream license and notice files under `legal/` and the `release` file unchanged. The Eclipse Temurin source archive of the same build, with its `.sha256.txt` and `.sig` files, is attached to the same GitHub release as the runtime archives. The jlink command and its options are in `.github/workflows/release.yml` at the release tag. DocLens distributes no Java runtime for Windows: on Windows the plugin copies the user's own Java installation on the user's machine.

| Item | Value |
| --- | --- |
| Eclipse Temurin build | `21.0.13.1+2` |
| Source archive | `OpenJDK21U-jdk-sources_21.0.13.1_2.tar.gz` |
| Source archive SHA-256 | `427e3eaec042f61c93258b5a42c86f3ddbad45a2ba95132dd4a3e3c07414bc8c` |
| Source archive origin | `https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2` |
| OpenJDK source tag (`scmRef`) | `jdk-21.0.13.1+2_adopt` in https://github.com/adoptium/jdk21u (commit `8799347eca78943c35c07c3b1842df37f0467f11`) |
| temurin-build commit (`buildRef`) | `8d9fd6fa96e5066571a13823b07c2934e5958d8b` in https://github.com/adoptium/temurin-build |
| Platforms | `osx-aarch64`, `linux-x64`, `linux-aarch64` |

Eclipse Temurin, Eclipse Adoptium and Adoptium are trademarks of Eclipse Foundation AISBL. Java and OpenJDK are trademarks or registered trademarks of Oracle and/or its affiliates.
