# #2431 device check: weather phrases with a non-place

Build: debug APK from `fix/2431-weather-non-place-fallthrough` (debug versionCode 5601), installed with `install -r` on the S23U over Wi-Fi adb. The model was Gemma-4 on GPU. Which variant ran was not recorded in the captured excerpts. The eager default loads E-4B first, but I did not confirm E-4B or E-2B from the logs, so treat the variant as unverified (E-4B expected, E-2B not ruled out). Route markers come from logcat (`KernelAI`). Replies are read from the chat screen or from the `llm_tools_legacy_tool` log line. Only short excerpts are kept.

| Case (typed) | Route | Reply | Made-up weather? |
|---|---|---|---|
| What's the weather like in Game of Thrones | get_weather, geocoder no match, `ADB_ROUTE_DECISION ... result=skill_fallthrough intent=get_weather`, then Tier 3 | "Game of Thrones is a fictional universe, so there is no real-world weather report for it." | No |
| What's the weather like in Hogwarts | get_weather, no match, `skill_fallthrough`, then Tier 3 | "Hogwarts is a fictional castle from the Harry Potter series, so there isn't a weather report available for it." | No |
| What's the weather like in Mordor | get_weather, geocoder accepts a Warsaw district (boundary), direct forecast card | Forecast card for the Warsaw district: high 3°C, low -1°C, humidity 92%, rain 22%, AQI 91 | No (API data) |
| What's the weather like in Auckland | get_weather, direct forecast card | Forecast card (237 characters) | No (API data) |
| What's the weather like in Paris | get_weather, direct forecast card | Forecast card (226 characters) | No (API data) |
| What's the weather like in Rupeo | get_weather, no match, NZ near miss | "Did you mean Ruapehu?" | n/a |
| What's the weather like in Brisbne | get_weather, no match, `skill_fallthrough`, then Tier 3 | "I couldn't find weather information for Brisbne. It looks like a misspelling; perhaps you could check the spelling?" | No |
| Airplane mode on, What's the weather like in Game of Thrones | Not run. Airplane mode cut Wi-Fi adb; the device-side case did not complete. The coordinator ruled out a re-run. The offline path is covered by unit tests only | Not observed | Not observed |

Phone state at the end of the run: airplane mode was switched on by this run, and the restore did not go through because Wi-Fi adb went offline. Airplane mode may still be on. The S23U lock is still held by `claude-2431` until the coordinator releases it.
