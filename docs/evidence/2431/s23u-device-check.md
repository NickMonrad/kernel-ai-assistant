# #2431 device check: weather phrases with a non-place

Build: debug APK from `fix/2431-weather-non-place-fallthrough` (debug versionCode 5601), installed with `install -r` on the S23U over Wi-Fi adb. The model was Gemma-4 on GPU. Route markers come from logcat (`KernelAI`). Replies are read from the chat screen or from the `llm_tools_legacy_tool` log line. Only short excerpts are kept.

| Case (typed) | Route | Reply | Made-up weather? |
|---|---|---|---|
| What's the weather like in Game of Thrones | get_weather, geocoder no match, `ADB_ROUTE_DECISION ... result=skill_fallthrough intent=get_weather`, then Tier 3 | "Game of Thrones is a fictional universe, so there is no real-world weather report for it." | No |
| What's the weather like in Hogwarts | get_weather, no match, `skill_fallthrough`, then Tier 3 | "Hogwarts is a fictional castle from the Harry Potter series, so there isn't a weather report available for it." | No |
| What's the weather like in Mordor | get_weather, geocoder accepts a Warsaw district (boundary), direct forecast card | Forecast card for the Warsaw district: high 3°C, low -1°C, humidity 92%, rain 22%, AQI 91 | No (API data) |
| What's the weather like in Auckland | get_weather, direct forecast card | Forecast card (237 characters) | No (API data) |
| What's the weather like in Paris | get_weather, direct forecast card | Forecast card (226 characters) | No (API data) |
| What's the weather like in Rupeo | get_weather, no match, NZ near miss | "Did you mean Ruapehu?" | n/a |
| What's the weather like in Brisbne | get_weather, no match, `skill_fallthrough`, then Tier 3 | "I couldn't find weather information for Brisbne. It looks like a misspelling; perhaps you could check the spelling?" | No |
| Airplane mode on, What's the weather like in Game of Thrones | Not run: airplane mode cut Wi-Fi adb before the reply could be read (see the PR body) | Pending | Pending |

Phone state at the end of the run: the phone had airplane mode on, and Wi-Fi adb was unreachable, so the restore could not run from here. The S23U lock was still held by `claude-2431`.
