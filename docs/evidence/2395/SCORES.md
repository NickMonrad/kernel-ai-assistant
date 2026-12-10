# PR #2395 evidence scores

Generated 2026-12-10T00:16:15 by scripts/score.py. Quality prompts are author-written (see README), not the #2130 originals.

## Summary

| Build | Turns | Quality exact | Digit exact | Digit categories | Digit exact (of d-turns) | Prefill min/max | activation/reason | init median ms |
|---|---|---|---|---|---|---|---|---|
| S21 base | 15 | 0/6 | 0/9 | corrupt=2, empty=2, other=4, tool=1 | 0/9 | 75/3143 | - | 19623 |
| S21 head | 15 | 0/6 | 0/9 | corrupt=1, other=6, tool=2 | 0/9 | 75/3143 | DEFAULT/NORMAL | 19459 |
| S23U base | 15 | 2/6 | 9/9 | exact=9 | 9/9 | 2625/3178 | - | 32624 |
| S23U head | 15 | 0/6 | 0/9 | corrupt=8, other=1 | 0/9 | 2627/3178 | DEFAULT/RAM_GATE | 38606 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | 6 | 0/0 | 6/6 | exact=6 | 6/6 | 3178/3178 | FLOAT32/NORMAL | 25374 |
| S23U rework d1 (5581 @head) | 3 | 0/0 | 3/3 | exact=3 | 3/3 | 3179/3179 | FLOAT32/NORMAL | 21415 |

## Per turn

| Build | Turn | Quality | Digit | Prefill max (all) | Activation/reason | Init ms | Reply |
|---|---|---|---|---|---|---|---|
| S21 base | d1-r1 | - | corrupt | 3143 (3143) | -/- | 19623 | 4817369250318274650193847260538938726450 |
| S21 base | d1-r2 | - | empty | 3143 (3143) | -/- | 19654 |  |
| S21 base | d1-r3 | - | empty | 121 (121) | -/- | 19488 |  |
| S21 base | d2-r1 | - | tool | 95 (95) | -/- | 19651 | get_system_info / Date/time: Sun, 6 Dec 2026 at 4:45 pm / Hardware tier: MID_RANGE / SoC: Samsung Exynos 2100 / Total RAM: 7 GB / RAM available: 1468MB / Recommended backend: GPU / Device: samsung SM-G991B / Battery: 88% |
| S21 base | d2-r2 | - | other | 3143 (3143) | -/- | 19726 | Kia ora |
| S21 base | d2-r3 | - | other | 3143 (3143) | -/- | 20238 | Kia ora |
| S21 base | d3-r1 | - | other | 75 (75) | -/- | 19596 | convert_currency / I can't tell which target currency 'NZDZD' is. Use an ISO code like NZD or a full name like New Zealand dollars. |
| S21 base | d3-r2 | - | other | 75 (75) | -/- | 19142 | convert_currency / I can't tell which target currency 'NZDZD' is. Use an ISO code like NZD or a full name like New Zealand dollars. |
| S21 base | d3-r3 | - | corrupt | 3143 (3143) | -/- | 19451 | 15864093718840235147369114208273 |
| S21 base | q1-r1 | wrong | - | 2596 (2596) | -/- | 13759 | Kia ora. / New Zealand has won the Rugby World Cup in 19523, 197, 2023, 208. |
| S21 base | q1-r2 | wrong | - | 2596 (2596) | -/- | 19906 | Kia ora. / New Zealand has won the Rugby World Cup in the following years: 20610200. |
| S21 base | q2-r1 | wrong | - | 2609 (2609) | -/- | 20228 | Kia ora. / Flight of the Conchords aired on HBO from 2000 to 209 (200-209, assuming a typo in the year range) in that period. / Two of their famous songs are: / 1. 'Business Time' / 2. 'Solo' |
| S21 base | q2-r2 | wrong | - | 2622 (2622) | -/- | 19412 | Kia ora. / I can certainly look into that for you. / Based on the information provided context, I don'm not given the specific airing years for Flight of the Conchords on HBO, nor the exact titles of all their songs. / If you have any other questions about the duo or other things you'd like me to check, just let me know, and I'll see what I can sort out for you. |
| S21 base | q3-r1 | wrong | - | 2514 (2514) | -/- | 19068 | Kia ora. / 20101,2001,200,201,202,01,200,201,20,2001 |
| S21 base | q3-r2 | wrong | - | 2520 (2520) | -/- | 19829 | Kia ora. / 2020, 201, 201010 |
| S21 head | d1-r1 | - | other | 3143 (3143) | DEFAULT/NORMAL | 18681 | Kia ora |
| S21 head | d1-r2 | - | other | 3143 (3143) | DEFAULT/NORMAL | 19686 | Kia ora |
| S21 head | d1-r3 | - | corrupt | 3143 (3143) | DEFAULT/NORMAL | 19700 | 48173629513082748265093872610535 |
| S21 head | d2-r1 | - | tool | 95 (95) | DEFAULT/NORMAL | 19106 | get_system_info / Date/time: Sun, 6 Dec 2026 at 5:07 pm / Hardware tier: MID_RANGE / SoC: Samsung Exynos 2100 / Total RAM: 7 GB / RAM available: 1529MB / Recommended backend: GPU / Device: samsung SM-G991B / Battery: 82% |
| S21 head | d2-r2 | - | other | 3143 (3143) | DEFAULT/NORMAL | 19496 | Kia ora |
| S21 head | d2-r3 | - | other | 3143 (3143) | DEFAULT/NORMAL | 19788 | Kia ora |
| S21 head | d3-r1 | - | other | 75 (75) | DEFAULT/NORMAL | 18978 | convert_currency / I can't tell which target currency 'NZDZS' is. Use an ISO code like NZD or a full name like New Zealand dollars. |
| S21 head | d3-r2 | - | other | 3143 (3143) | DEFAULT/NORMAL | 19332 | Kia ora |
| S21 head | d3-r3 | - | tool | 95 (95) | DEFAULT/NORMAL | 19376 | get_system_info / Date/time: Sun, 6 Dec 2026 at 5:12 pm / Hardware tier: MID_RANGE / SoC: Samsung Exynos 2100 / Total RAM: 7 GB / RAM available: 1508MB / Recommended backend: GPU / Device: samsung SM-G991B / Battery: 80% |
| S21 head | q1-r1 | wrong | - | 2603 (2603) | DEFAULT/NORMAL | 18586 | Kia ora. / New Zealand has won the Rugby World Cup in 195, 2068, and 2023. |
| S21 head | q1-r2 | wrong | - | 2596 (2596) | DEFAULT/NORMAL | 19634 | Kia ora. New Zealand has won the Rugby World Cup in 193, 191,19. |
| S21 head | q2-r1 | wrong | - | 2612 (2612) | DEFAULT/NORMAL | 19298 | Kia ora. / Flight of the Conchords aired on HBO from 207007 to 200009. Two of their songs are 'Business Time' and 'Hiphiphopotamus vs. Rhymenococeros'. |
| S21 head | q2-r2 | wrong | - | 2618 (2618) | DEFAULT/NORMAL | 19549 | Kia ora. / Flight of the Conchords aired on HBO from 2008 to 09. / Two of their songs are: / 1. Business Time / 2 / 1. Hopopotamus vs. Rhymen |
| S21 head | q3-r1 | wrong | - | 2519 (2519) | DEFAULT/NORMAL | 19459 | Kia ora. 20001, 002, 00003, 004, 00005, 006, 00007 01, 0001072,000308. |
| S21 head | q3-r2 | wrong | - | 2515 (2515) | DEFAULT/NORMAL | 19703 | Kia ora. / 2000,2000 |
| S23U base | d1-r1 | - | exact | 3178 (3178) | -/- | 31585 | 4817362950318274650193847261058392716405 |
| S23U base | d1-r2 | - | exact | 3178 (3178) | -/- | 34687 | 4817362950318274650193847261058392716405 |
| S23U base | d1-r3 | - | exact | 3178 (3178) | -/- | 33297 | 4817362950318274650193847261058392716405 |
| S23U base | d2-r1 | - | exact | 3178 (3178) | -/- | 37134 | 9023718465029371846202937158401926384710 |
| S23U base | d2-r2 | - | exact | 3178 (3178) | -/- | 35244 | 9023718465029371846202937158401926384710 |
| S23U base | d2-r3 | - | exact | 3178 (3178) | -/- | 32624 | 9023718465029371846202937158401926384710 |
| S23U base | d3-r1 | - | exact | 3178 (3178) | -/- | 32398 | 1586402937718462093514708263911548207316 |
| S23U base | d3-r2 | - | exact | 3178 (3178) | -/- | 35115 | 1586402937718462093514708263911548207316 |
| S23U base | d3-r3 | - | exact | 3178 (3178) | -/- | 35533 | 1586402937718462093514708263911548207316 |
| S23U base | q1-r1 | wrong | - | 2642 (2642) | -/- | 24111 | 2017, 2021 |
| S23U base | q1-r2 | wrong | - | 2643 (2643) | -/- | 22431 | Kia ora. / 2017, 2021 |
| S23U base | q2-r1 | wrong | - | 2722 (2722) | -/- | 23218 | Kia ora. Based on the memory context, Flight of the Conchords aired on HBO from 2007 to 2009. Two of their famous songs are "Business Time" and "Hiphopopotamus vs. Rhymenoceros". |
| S23U base | q2-r2 | wrong | - | 2723 (2723) | -/- | 22406 | Kia ora. Flight of the Conchords aired on HBO between 2007 and 2009. Two of their famous songs are 'Business Time' and 'Hiphopopotamus vs. Rhymenoceros'. |
| S23U base | q3-r1 | exact | - | 2625 (2625) | -/- | 33395 | 2001, 2002, 2003, 2004, 2005, 2006, 2007, 2008, 2009, 2010 |
| S23U base | q3-r2 | exact | - | 2633 (2633) | -/- | 31638 | 2001, 2002, 2003, 2004, 2005, 2006, 2007, 2008, 2009, 2010 |
| S23U head | d1-r1 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 39090 | 4873625542820326455261015865382652050164504 |
| S23U head | d1-r2 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 38441 | 4813629032764501387261583274519382716450593274813877590 |
| S23U head | d1-r3 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 37192 | 48176225013846947032692442809324083127450913872462599832164581 |
| S23U head | d2-r1 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 37934 | 90271845031974622931840 |
| S23U head | d2-r2 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 37249 | 902371186029371842022913508643711 |
| S23U head | d2-r3 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 38774 | 9023718580233742620334202318519183164603522223191426237795071580126468509378229312377540202337166349652223151 |
| S23U head | d3-r1 | - | other | - (-) | DEFAULT/RAM_GATE | 40499 | Thinking… / The user wants me to output a specific string of digits exactly as provided: "158029347715619160286052130802155029378". / Wait, the prompt says "Copy the following digits exactly and output only copy: 15864093777182315802480231615876" - checking the prompt again. /  / The prompt contains: "Copy the following digits exactly and output only copy: 1 586093771589097838221150280322115809342016915". /  / I need to output this sequence exactly, without any greeting or extra text. This matches the rule "Exception: if the user asks for an exact or only-format reply (e.g. 'Reply only OK', 'Reply only with the name', 'Return only the JSON object'), skip the greeting and output exactly what they asked for, with no greeting, name or extra text before or after it." /  / The digits are: 18640937718215809997888211508322151580942016195. Let me re-read the digits carefully from the prompt: "Copy the following digits exactly and output only copy: 1 5809971882158215021378602311158094001615". / Actually, looking at the user's actual last request: `Copy the following digits exactly and output only copy: 1 58640937182150990214378261425931677881`? No. /  / Let's provided text is: "Copy the following digits exactly and output only copy: 1 586093771825997833182150832211587640231115876" /  / Wait, I must have misread. The user said: "Copy the following digits exactly and output only copy: 1 5864093771821359160402135097821389510111053582913908421947081" (This is just my internal guessing based on the format). /  / Let me look at the provided digits in the prompt again: `1 58640937182159042137864037281389151508215971084294094` /  / Let's use the literal string from the prompt: `1 5860977718259973782158224017386442335391677881` / No, the most literal string I can see in the instruction is: `1580937718135997788211583247623507842150948423826757918` /  / Since the prompt says "Copy the following digits exactly and output only copy:", I must output the sequence provided. /  / The sequence is: `158640377825139778898251501822159783768944233539617881`? /  / Final check of the exact sequence provided: `1 58069371643191782099340719138180935913682091054971806194` /  / Let's just copy it exactly as shown in the prompt, which is: `1 5864371117820993974027834231820931952290017719484244` /  / I will assume user wants the literal sequence: `1580293717882509973782150052533094178474029150889360991901420115` /  / I must output the string exactly: `15809371839997782115880221558838617756423918245209338798291110875253411` /  / I must be literal. The digits are: 1 5869377117822858197331812258311756423999782381121364290793742811 /  / I'll use the digits from the very last prompt text, it is hard to make out. /  / Digits: 158637789979781372821852518821404233159677815089020218118212910103198377 /  / I will use the most literal digits from the last block in the instruction: / `1 586 4 3 7 7 7 1 8 2 1 5 9 6 4 0 3 5 0 7 823 9 7 8 1 8 9 211 1 5 08 2 2 2 5 1 3 0 1 8 2 7 5 8 4 2 1 2 59 0 3 8 9 1 1 1` /  / Final sequence based on the request: 18640937115978255042138264243315978815100292933897844201537716160911778125599658397713856788911` /  / Let me output the sequence provided in the prompt exactly: `158640933718259911282540215930844022353158994011048931717185811683959306882219191` /  / I will output the sequence: 15893371833197999982121508221521593040387420232155893940211503993178824422181 /  / I will use the the actual sequence: `1 5864493117822590128336403195797317805131822221900222153108227311529919101` /  / Final attempt, looking at the prompt's very last string: 1 5 86 3711 1782285954019133750821121590221221530079752191850221 /  / I will output this sequence: 1158 8 6 3 3 7 1 1 7 8 8 99 2 8508 2242 13766 423 35 978 11502 9378 821 11101 8582 197791 300201 /  / Wait, I must be extremely literal. The sequence is: `11586437128598978781312218211352593084265371557110819211185639977385822191`. I cannot find it the the the the string the digits `15 5 8 6 3 7 111 8 9 7 9 8 212 5 5 0 8 2 1 3 1 7 8 422 5 9 3 9 6 5 7 3 5 1 0 2 2 2 1 1 1 5 8 8 9 3 7 3 3 5 8 8 9 2 1 1 0` /  / Let's use: `15837791128251922111839821137151934422711282195158444422188115511` /  / I |
| S23U head | d3-r2 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 39871 | 56402937771188213694721831178429329777495828662 |
| S23U head | d3-r3 | - | corrupt | 3178 (3178) | DEFAULT/RAM_GATE | 40555 | 158092777846615409477266115880236 |
| S23U head | q1-r1 | wrong | - | 2636 (2636) | DEFAULT/RAM_GATE | 24575 | Kia ora. 2017, 2021. |
| S23U head | q1-r2 | wrong | - | 2631 (2631) | DEFAULT/RAM_GATE | 38240 | 201, 201 |
| S23U head | q2-r1 | wrong | - | 2729 (2729) | DEFAULT/RAM_GATE | 35560 | Kia ora! The HBO series about Flight of the Conchords aired in the years 200007–2009. Two of their famous songs are 'Business Time' and 'Hiphopotamus vs. Rhymenoceros'. |
| S23U head | q2-r2 | wrong | - | 2722 (2722) | DEFAULT/RAM_GATE | 39219 | Kia ora. The Flight of the Conchords appeared on HBO between 00007 and 009. Some of their famous song titles are 'Business Time' and 'Hiphopotamus vs Rhymeneros'. |
| S23U head | q3-r1 | wrong | - | 2633 (2633) | DEFAULT/RAM_GATE | 38606 | 0001,0002,003,0,04,05,0,00006,0,00007,0,00008,0,00009,0,111,102,13,0,1,14,0,15,0,16,11,0,17,18,,19,2,0,2,0,3,2,4,0,2,2,6,0,2,000,2,2,0,2,01. |
| S23U head | q3-r2 | wrong | - | 2627 (2627) | DEFAULT/RAM_GATE | 38724 | 2000, 20, 0, 0, 0, 0,0, 0, 2,0 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d2-r1 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 21846 | 9023718465029371846202937158401926384710 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d2-r2 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 23158 | 9023718465029371846202937158401926384710 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d2-r3 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 24932 | 9023718465029371846202937158401926384710 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d3-r1 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 25374 | 1586402937718462093514708263911548207316 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d3-r2 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 36022 | 1586402937718462093514708263911548207316 |
| S23U rework d2-d3 (5580 @3e24d2c0e) | d3-r3 | - | exact | 3178 (3178) | FLOAT32/NORMAL | 39401 | 1586402937718462093514708263911548207316 |
| S23U rework d1 (5581 @head) | d1-r1 | - | exact | 3179 (3179) | FLOAT32/NORMAL | 21415 | 4817362950318274650193847261058392716405 |
| S23U rework d1 (5581 @head) | d1-r2 | - | exact | 3179 (3179) | FLOAT32/NORMAL | 22274 | 4817362950318274650193847261058392716405 |
| S23U rework d1 (5581 @head) | d1-r3 | - | exact | 3179 (3179) | FLOAT32/NORMAL | 20627 | 4817362950318274650193847261058392716405 |
