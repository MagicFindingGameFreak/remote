# LG Remote

An Android remote for LG webOS TVs (built for the OLED C4): D-pad, volume, channels, playback, power, and one-tap buttons for YouTube, Spotify, Hulu, Disney+, Netflix and Prime Video.

## Install
Download `LG-Remote.apk` from the **latest** release on your phone and open it (allow "install unknown apps" for your browser when asked).

## First run
1. TV on, phone on the same Wi-Fi.
2. The app finds the TV automatically (or tap **TV setup** and enter its IP).
3. Accept the pairing prompt on the TV. That's it, it remembers.

To turn the TV **on** from the app, enable on the TV: Settings > General > Devices > External Devices > **TV On With Mobile** (Turn on via Wi-Fi). Connect once while the TV is on so the app learns its address.

Every push to `main` builds a new APK (GitHub Actions) that installs over the old one.
