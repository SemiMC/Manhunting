SANTA HUNT - Fabric mod for Minecraft Java 26.4.1

BUILD (option A, nothing to install)
1. Make a free GitHub account and a new repository.
2. Upload everything from this folder.
3. The .github folder is hidden and drag-and-drop may skip it. If so:
   Add file > Create new file, name it .github/workflows/build.yml, paste the contents.
4. Open the Actions tab, wait for "build", download santahunt-jar.

BUILD (option B, on your PC)
Install JDK 25 and Gradle 9.8.0, open a terminal in this folder, run: gradle build
The jar is in build/libs/.

INSTALL (the host AND every friend)
Fabric Loader 0.20.1+, then put in the mods folder:
Fabric API for 26.4.1, Essential for 26.4.1, and the santahunt jar.

PLAY
Host the world with Essential. In survival, type /start. /pause freezes Santa, /start resumes.
Santa ignores creative and spectator players.
