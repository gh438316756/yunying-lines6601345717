# Global Douban Spider

`GlobalDouban.java` is a CatVod Java Spider plugin for the Yunying Selected line. It delegates the poster catalogue to the existing Douban Spider, searches the configured searchable sources in priority order, resolves source results through their original source class loaders, and combines playable episode groups. Play IDs retain the source key, source flag, and original episode ID so playback routes back to the provider.

The host app's current loader registry is used to open each provider's existing `jar` or the line's main `spider` package. This keeps each provider on the same implementation and extension settings already used by the line. The adapter currently depends on the obfuscated `fi` / `za` / `ke1` / `pr3` loader registry in the Yunying build. A host-app update that changes that registry needs a corresponding adapter update and another device test.

Build with `build.ps1`. Set `CATVOD_API_JAR` to the `catvod-api.jar` from the matching FongMi/CatVodSpider release and ensure Android SDK build-tools 36.0.0 and android-36 are installed. The script builds the jar, updates its MD5 in `yy.json`, and preserves the existing line address and backup.
