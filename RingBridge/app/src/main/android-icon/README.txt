Android Studio: copy the folders inside res/ into app/src/main/res/.
Delete existing ic_launcher*.webp files (and drawable ic_launcher_foreground/background) to avoid duplicates.
AndroidManifest.xml <application>:
  android:icon="@mipmap/ic_launcher"
  android:roundIcon="@mipmap/ic_launcher_round"
play-store-512.png is for the Google Play listing.
