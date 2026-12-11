Cursed King — Fabric 1.21.1

BUILD THE JAR ONLINE (NO LOCAL GRADLE INSTALLATION)

1. Sign in to GitHub and create a new empty repository.
2. Upload the contents of this project folder to the repository, including the hidden .github folder.
3. Open the repository's Actions tab.
4. Select "Build Fabric 1.21.1 mod" on the left.
5. Click "Run workflow". A push to main/master also triggers the build automatically.
6. When the run finishes, open it and download the artifact named "cursed-king-fabric-1.21.1".
7. Extract the artifact. Put the .jar inside your Minecraft mods folder, alongside Fabric API.

The workflow uses Java 21 and Gradle 8.10.2 on GitHub's build servers.
If it fails, open the failed run and copy the first error from the "Build mod" step. That will reveal the actual source or dependency problem.
