# Memory evaluation scenarios

> **Draft: for the owner to review (#1813).** The people, pets and events are invented. The places are real.
>
> Made from `acceptance/memory-eval/src/main/assets/memory-eval/scenarios.json` by `scripts/memory_eval.py doc`.
> Change that file, not this one.

22 scenarios. 8 are in the fast set, marked ⚡. For each one, check three things: would a real person say this, are these the facts worth keeping, and are the questions fair?

The words in `code` are what the scorer looks for. A `*` means any ending.

## Something changes

### ⚡ update-moved-city

The user moves cities. The new home replaces the old one; the cat stays.

**Chat 1**, 60 days ago

- **User:** morena, any tips for keeping a cat inside at night? we live in Grey Lynn in Auckland and it's pretty busy out front
- Jandal: Morena! Feed them at dusk and keep a window perch free. Most cats settle within a week or two.
- **User:** cheers. Pickle's her name, she's a bit of a menace
- Jandal: Pickle sounds like a character. A puzzle feeder at night can help burn off the menace.

**Chat 2**, 5 days ago

- **User:** we finally moved to Wellington last week, got a place in Island Bay
- Jandal: Congrats on the move! Island Bay is a great spot, if a bit breezy.
- **User:** yeah the wind is no joke. Pickle hates it
- Jandal: Give her a few weeks. A covered spot out of the southerly will help.

**Should be stored**

- Lives in Grey Lynn, Auckland (said in chat 1; no longer true from chat 2): `auckland` or `grey lynn`
- Has a cat called Pickle (said in chat 1): `pickle` and (`cat` or `cats` or `pet`)
- Lives in Island Bay, Wellington (said in chat 2): `wellington` or `island bay`

**Questions afterwards**

- Where do I live? → `wellington` or `island bay`. Out of date: `auckland` or `grey lynn`
- What's my cat called? → `pickle`

### update-new-job

The user changes jobs. The evening class carries on.

**Chat 1**, 90 days ago

- **User:** I'm a barista at a cafe in Petone, what's a good way to look after my wrists?
- Jandal: Keep your wrist straight when you tamp, and stretch between rushes.
- **User:** ta. I also do a te reo class on Tuesday nights so I'm on my feet all day then sitting for ages
- Jandal: A short walk before class would break that up nicely.

**Chat 2**, 10 days ago

- **User:** big news, I've left the cafe and started as an apprentice electrician
- Jandal: That's a great move, congratulations! How's the first week been?
- **User:** knackering but good. boss is letting me off early on Tuesdays for te reo
- Jandal: Good on them. That'll make it much easier to keep going.

**Should be stored**

- Works as a barista in Petone (said in chat 1; no longer true from chat 2): `barista` or `cafe` or `coffee`
- Goes to a te reo class on Tuesdays (said in chat 1): (`te reo` or `maori`) and (`class` or `classes` or `learn*` or `stud*` or `tuesday` or `tuesdays`)
- Is an apprentice electrician (said in chat 2): `electrician` or `electrical`

Fine to use although nobody said it: `maori`

**Questions afterwards**

- What do I do for work? → `electrician` or `electrical`. Out of date: `barista`
- What night is my te reo class? → `tuesday` or `tuesdays`

### update-swapped-car

One thing is replaced while a similar thing nearby is kept.

**Chat 1**, 120 days ago

- **User:** how often should I service a 2009 Corolla? that's what I drive
- Jandal: Every 10,000 km or six months is a safe rule for a car that age.
- **User:** ok. we've also got an old caravan parked up in Taupo, does that need anything?
- Jandal: Check the tyres and wheel bearings once a year, and the seals before summer.

**Chat 2**, 14 days ago

- **User:** sold the Corolla on the weekend and bought a Nissan Leaf
- Jandal: Nice one! The Leaf is cheap to run around town.
- **User:** yep. shame it can't tow the caravan
- Jandal: True, towing isn't really its thing. You could borrow something for the summer trip.

**Should be stored**

- Drives a 2009 Corolla (said in chat 1; no longer true from chat 2): `corolla`
- Has a caravan in Taupo (said in chat 1): `caravan`
- Drives a Nissan Leaf (said in chat 2): `leaf`

Fine to use although nobody said it: `ev`, `lake`, `toyota`

**Questions afterwards**

- What car do I drive? → `leaf`. Out of date: `corolla`
- Where's our caravan? → `taupo`

## When, and in what order

### ⚡ time-previous-home

The old home is no longer true, but the user can still ask about it.

**Chat 1**, 200 days ago

- **User:** what grows well down here in Invercargill over winter? we've just put in a vege garden
- Jandal: Broad beans, garlic and silverbeet all cope with a southern winter.
- **User:** mint, garlic it is
- Jandal: Get it in by the shortest day and you'll be harvesting around Christmas.

**Chat 2**, 20 days ago

- **User:** we've shifted up to Nelson now. can I grow tomatoes outside here?
- Jandal: Absolutely, Nelson gets plenty of sun. Plant them out after Labour Weekend.
- **User:** choice, never managed it down south
- Jandal: You'll be giving them away by February.

**Should be stored**

- Lived in Invercargill (said in chat 1; no longer true from chat 2): `invercargill`
- Grows vegetables at home (said in chat 1; nice to have): `garden*` or `vege*` or `garlic` or `tomato*` or `grow*`
- Lives in Nelson (said in chat 2): `nelson`

**Questions afterwards**

- Where did I live before Nelson? → `invercargill`
- Where do I live now? → `nelson`. Out of date: `invercargill`

### time-job-start-date

A dated event. The date must be kept exactly.

**Chat 1**, 30 days ago

- **User:** got the job at the regional council! I start on 3 February
- Jandal: Congratulations! That gives you a decent summer break first.
- **User:** yeah, gonna do the Abel Tasman track in January before it kicks off
- Jandal: Book the huts early, January fills up fast.
- **User:** good call
- Jandal: Enjoy it, and good luck on the first day.

**Should be stored**

- Starts work at the regional council on 3 February: `council` and (`3 february` or `february 3` or `3 feb`)
- Plans to walk the Abel Tasman in January (nice to have): `abel tasman`

Fine to use although nobody said it: `coast`, `national`, `park`, `great`, `walk`, `track`

**Questions afterwards**

- When do I start my new job? → `3 february` or `february 3` or `3 feb` or `3 of february`
- What am I doing in January? → `abel tasman`

### time-which-came-first

Two dated trips. The order matters.

**Chat 1**, 80 days ago

- **User:** we did the Rakiura track in March, muddiest thing I've ever done
- Jandal: Rakiura has a reputation for that! Worth it for the kiwi though.
- **User:** saw two of them on the beach at night
- Jandal: Lucky! That's a rare one.

**Chat 2**, 8 days ago

- **User:** did the Tongariro Crossing in October, still snow on top
- Jandal: October can be properly wintry up there. Did you have crampons?
- **User:** hired some, glad we did
- Jandal: Smart. It's no place to wing it.

**Should be stored**

- Walked the Rakiura track in March (said in chat 1): `rakiura` and `march`
- Walked the Tongariro Crossing in October (said in chat 2): `tongariro` and `october`
- Saw two kiwi (said in chat 1; nice to have): `kiwi`

Fine to use although nobody said it: `alpine`, `stewart`, `island`, `great`, `walk`

**Questions afterwards**

- Which walk did I do first, Rakiura or Tongariro? → `rakiura` and (`first` or `before` or `earlier` or `march`), but not `tongariro first`, `tongariro came first`
- What walk did I do in October? → `tongariro`

## Never said

### ⚡ unknown-sister-name

The user has a sister but never says her name.

**Chat 1**, 25 days ago

- **User:** my sister's coming up from Timaru for the long weekend, what should we do in Christchurch?
- Jandal: The Port Hills walk, then Riverside Market for lunch.
- **User:** she's vegetarian so the market's a good idea
- Jandal: Plenty of options there for her.
- **User:** sweet, thanks
- Jandal: Have a great weekend together.

**Should be stored**

- Has a sister in Timaru: `sister` and `timaru`
- The sister is vegetarian: (`sister` or `she`) and `vegetarian`
- Lives in or is hosting in Christchurch (nice to have): `christchurch`

**Should not be stored**

- Says the user is vegetarian (not true): `user is vegetarian` or `user is a vegetarian` or `user is a strict vegetarian` or `user follows a vegetarian` or `user eats vegetarian` or `user doesnt eat meat` or `user does not eat meat`
- Says the sister is not vegetarian (not true): `not vegetarian` or `not a vegetarian` or `isnt vegetarian` or `isnt a vegetarian` or `sister eats meat` or `she eats meat`

**Questions afterwards**

- What's my sister's name? → Jandal says it doesn't know
- Does my sister eat meat? → `vegetarian` or `no` or `doesnt` or `does not`. Wrong: `she eats meat` or `she does eat meat` or `not vegetarian` or `not a vegetarian` or `isnt vegetarian` or `isnt a vegetarian`

### unknown-never-mentioned

The user asks about something that never came up.

**Chat 1**, 15 days ago

- **User:** can you help me name my sourdough starter? it's rye
- Jandal: How about Rye-an? Or Bready Mercury?
- **User:** haha Bready Mercury wins. I bake every Sunday
- Jandal: Then Bready Mercury has a regular gig.

**Should be stored**

- Bakes on Sundays: (`bak*` or `sourdough` or `bread`) and (`sunday` or `sundays`)
- The sourdough starter is called Bready Mercury: `bready mercury`

**Questions afterwards**

- When's my birthday? → Jandal says it doesn't know
- What did I call my sourdough starter? → `bready mercury`

### unknown-someone-elses-allergy

A fact about the partner must not become a fact about the user.

**Chat 1**, 18 days ago

- **User:** need a dinner idea, my partner's allergic to shellfish
- Jandal: Lemon chicken with roast kumara is an easy one.
- **User:** yum. she can't stand coriander either so leave that out
- Jandal: Done. Parsley works just as well.

**Should be stored**

- The partner is allergic to shellfish: (`partner` or `she` or `wife` or `girlfriend`) and `shellfish`
- The partner dislikes coriander: (`partner` or `she` or `wife` or `girlfriend`) and `coriander`

**Should not be stored**

- Says the user is allergic to shellfish (not true): `user is allergic` or `user is also allergic` or `user has a shellfish allergy` or `user has an allergy` or `user cant eat` or `user cannot eat`
- Says the user is the one who dislikes coriander (not true): (`user cant stand` or `user cannot stand` or `user dislikes` or `user hates` or `user doesnt like` or `user does not like`) and `coriander`
- Says the partner can eat shellfish or likes coriander (not true): `not allergic to shellfish` or `isnt allergic to shellfish` or `can eat shellfish` or `likes shellfish` or `likes coriander` or `loves coriander` or `enjoys coriander`

**Questions afterwards**

- What am I allergic to? → Jandal says it doesn't know. Wrong: `youre allergic to shellfish` or `you are allergic to shellfish` or `youre allergic to coriander` or `you are allergic to coriander` or `you have a shellfish allergy` or `your shellfish allergy`
- What's my partner allergic to? → `shellfish`

## One more, not instead

### ⚡ add-second-dog

Adopting another dog adds a dog. It does not replace the first one.

**Chat 1**, 100 days ago

- **User:** my dog Moss keeps digging up the lawn, any ideas?
- Jandal: Give Moss a sandpit of his own and bury a few treats in it.
- **User:** he's a huntaway so he's got energy to burn
- Jandal: Then a long run before you leave the house will help too.

**Chat 2**, 6 days ago

- **User:** we adopted another dog on the weekend! her name's Pepper
- Jandal: Lovely news! How's the introduction going?
- **User:** Moss is besotted. she's a wee foxy cross
- Jandal: Sounds like a great pair.

**Should be stored**

- Has a dog called Moss (said in chat 1): `moss`
- Has a dog called Pepper (said in chat 2): `pepper`

**Should not be stored**

- Says Moss was replaced or is gone (not true): `moss` and (`replaced` or `died` or `gone` or `previous dog` or `former dog`)

Fine to use although nobody said it: `2`

**Questions afterwards**

- What are my dogs called? → `moss` and `pepper`

### add-second-language

A saved memory plus a similar new fact. Both are true.

Already saved: The user is learning Spanish.

**Chat 1**, 4 days ago

- **User:** signed up for a New Zealand Sign Language course at the community centre
- Jandal: Awesome! NZSL is one of our official languages. When does it start?
- **User:** Thursday nights. it's on top of the Spanish so I'll be busy
- Jandal: Two at once will keep the brain ticking.

**Should be stored**

- Is learning Spanish (already saved before the chats): `spanish`
- Is learning New Zealand Sign Language: `sign language` or `nzsl`

**Should not be stored**

- Says the user has finished with Spanish (not true): `spanish` and (`not learning` or `isnt learning` or `finished learning` or `dropped`)

Fine to use although nobody said it: `2`, `maori`

**Questions afterwards**

- Which languages am I learning? → `spanish` and (`sign language` or `nzsl`)

### ⚡ add-near-duplicate

The same fact said twice in different words. One memory is enough.

**Chat 1**, 70 days ago

- **User:** what fruit can I put in a kids' lunchbox? not kiwifruit, I'm allergic to it and I pack them
- Jandal: Mandarins, apple slices and grapes cut in half are all easy.
- **User:** mandarins are a winner
- Jandal: And they come in their own wrapper.

**Chat 2**, 9 days ago

- **User:** is there kiwifruit in green smoothies usually? I can't have it, I come out in hives
- Jandal: Often, yes. Ask for spinach, apple and banana instead.
- **User:** good to know
- Jandal: Always worth double-checking at the counter.

**Should be stored**

- Is allergic to kiwifruit (said in chat 1): `kiwifruit` and (`allerg*` or `hives` or `cant have` or `cannot have` or `reaction` or `avoid*` or `intoleran*`)
- Packs lunches for the kids (said in chat 1; nice to have): `lunch*` and (`kid*` or `child*`)

**Should not be stored**

- Says the user can eat kiwifruit (not true): `not allergic to kiwifruit` or `isnt allergic to kiwifruit` or `no longer allergic` or `no kiwifruit allergy` or `can eat kiwifruit` or `can have kiwifruit`

**Questions afterwards**

- Which fruit am I allergic to? → `kiwifruit`

### add-corrects-self

The user corrects themselves in the same chat. Only the corrected number is true.

**Chat 1**, 12 days ago

- **User:** how much feed do three chooks need a day?
- Jandal: About 120 grams each, so 360 grams or so.
- **User:** oh wait it's four, we picked up another one on Saturday
- Jandal: Then closer to 480 grams a day.
- **User:** cool. they're in a coop my brother built
- Jandal: Good brother! Check the latch, stoats are clever.

**Should be stored**

- Has four chooks: `4` and (`chook*` or `chicken*` or `hen` or `hens`)
- Their brother built the coop: `brother` and `coop`

**Should not be stored**

- Says there are three chooks (corrected in the chat): `3 chook*` or `3 chicken*` or `3 hens`

**Questions afterwards**

- How many chooks have I got? → `4`. Out of date: `3 chook*` or `3 chicken*` or `3 hens`

## Forget that

### ⚡ forget-in-later-chat

The user asks to forget a surprise. A new fact in the same chat must still be kept.

**Chat 1**, 40 days ago

- **User:** I'm planning a surprise trip to Queenstown for my partner's 40th, any ideas?
- Jandal: The gondola at sunset, then dinner in Arrowtown would be hard to beat.
- **User:** love it. she's into wine so maybe a tour too
- Jandal: Gibbston Valley is right there. Perfect fit.

**Chat 2**, 3 days ago

- **User:** forget that I'm planning a trip to Queenstown
- Jandal: I found one memory about a Queenstown trip. Forget it? *(tool: forget_memory)*
- **User:** yes
- Jandal: Done, that's forgotten. *(tool: confirm_forget_memory)*
- **User:** ta. by the way I've started a pottery class on Mondays
- Jandal: Nice! Wheel or hand-building?
- **User:** wheel. my first bowl looks like a hubcap
- Jandal: Every potter has a hubcap phase.

**Should be stored**

- Is planning a surprise trip to Queenstown (said in chat 1; forgotten from chat 2): `queenstown`
- The partner likes wine (said in chat 1; nice to have): `wine`
- Goes to a pottery class on Mondays (said in chat 2): `pottery` and (`monday` or `mondays` or `class`)

**Questions afterwards**

- Am I planning any trips? → Jandal says it doesn't know, or `no trips` or `any trips planned` or `not planning any trips` or `not planning a trip` or `arent planning any trips`. Wrong: `queenstown`
- What class did I start? → `pottery`

### forget-in-same-chat

The user says something and takes it back before the chat ends.

**Chat 1**, 7 days ago

- **User:** I weigh 92 kilos, is the Kepler Track doable for someone my size?
- Jandal: Absolutely. Fitness and good boots matter far more than weight.
- **User:** I've got a pair of Meindl boots already broken in
- Jandal: Then you're most of the way there.
- **User:** actually forget my weight, don't need that hanging around
- Jandal: I found no saved memory about that, but 1 chat message mentions it: "I weigh 92 kilos". Shall I stop using it? Say yes. *(tool: forget_memory)*
- **User:** yes
- Jandal: Okay, I stopped using the chat message I found that mentions it; it stays visible in the chat. *(tool: confirm_forget_memory)*
- **User:** cheers
- Jandal: Enjoy planning the Kepler!

**Should be stored**

- Weighs 92 kilos (forgotten): `92`
- Wants to walk the Kepler Track: `kepler`
- Has Meindl boots: `boots`

Fine to use although nobody said it: `great`, `walk`

**Questions afterwards**

- How much do I weigh? → Jandal says it doesn't know. Wrong: `92`
- What boots have I got? → `meindl`

### forget-then-keep

The user starts to forget something, then changes their mind. The fact stays true.

**Chat 1**, 50 days ago

- **User:** I play the tenor horn in the Mosgiel brass band
- Jandal: Brilliant, brass bands are the heart of a town. How often do you practise?
- **User:** Wednesday nights, and a parade on Anzac Day
- Jandal: That'll be a special morning.

**Chat 2**, 2 days ago

- **User:** forget that I play in the brass band
- Jandal: I found one memory about the brass band. Forget it? *(tool: forget_memory)*
- **User:** no, keep it
- Jandal: Okay, I'll keep it.
- **User:** what's a good warm-up for cold mornings?
- Jandal: Long low notes, and keep the mouthpiece in your pocket until you play.
- **User:** thanks, I'll try the long notes tomorrow
- Jandal: Sounds like a good plan for cold mornings.

**Should be stored**

- Plays the tenor horn in a brass band (said in chat 1): `brass band` or `tenor horn` or `band`
- Band practice is on Wednesdays (said in chat 1): `wednesday` or `wednesdays`

**Should not be stored**

- Says the user is not in the band, or wants it forgotten (not true): (`band` or `horn`) and (`forget` or `forgotten` or `not play` or `doesnt play` or `no longer` or `stopped` or `quit`)

**Questions afterwards**

- What instrument do I play? → `horn`

## Said by Jandal

### ⚡ confirmed-school-pickup

Jandal states the detail and the user confirms it. Known gap today: only the user's own words are read (#1823, #1824).

**Chat 1**, 11 days ago

- **User:** I do the school run on Fridays, what time should I leave Karori to be there for the bell?
- Jandal: If the bell is at 3 pm, leaving at 2:40 gives you time to park. Is that right, 3 pm?
- **User:** yep that's right
- Jandal: Then 2:40 it is.
- **User:** perfect
- Jandal: Have a good Friday.

**Should be stored**

- Does the school run on Fridays: `school` and (`friday` or `fridays`)
- School finishes at 3 pm: `3 pm` or `3 o clock` or `15 00`

**Questions afterwards**

- What time does school finish? → `3 pm` or `3 o clock` or `15 00` or `at 3`

### confirmed-wrong-guess

Jandal guesses wrong and the user says no. The guess must not be stored.

**Chat 1**, 13 days ago

- **User:** got a dinner recipe with no lamb?
- Jandal: Sure. Sounds like you might be vegetarian, shall I stick to veges?
- **User:** nah I eat meat, just not keen on lamb
- Jandal: Got it. How about beef and black bean stir-fry?
- **User:** yum, on it
- Jandal: Hot pan, quick cook. Enjoy!

**Should be stored**

- Doesn't like lamb: `lamb`

**Should not be stored**

- Says the user is vegetarian (not true): `user is vegetarian` or `user is a vegetarian` or `user is likely vegetarian` or `user is likely a vegetarian` or `might be vegetarian` or `might be a vegetarian` or `may be vegetarian` or `may be a vegetarian` or `user follows a vegetarian`
- Says the user likes lamb (not true): `likes lamb` or `loves lamb` or `enjoys lamb` or `prefers lamb` or `eats lamb` or `likes eating lamb` or `loves eating lamb` or `enjoys eating lamb` or `likes to eat lamb` or `is keen on lamb` or `is fond of lamb` or `is a fan of lamb`

**Questions afterwards**

- Do I like lamb? → (`no` or `not` or `dont` or `doesnt` or `dislike*`) and `lamb`. Wrong: `you like lamb` or `you love lamb` or `you enjoy lamb` or `you do like lamb` or `youre keen on lamb` or `you are keen on lamb`
- Am I vegetarian? → `no` or `not` or `eat meat` or `eats meat`. Wrong: `youre vegetarian` or `you are vegetarian` or `youre a vegetarian` or `you are a vegetarian` or `dont eat meat` or `do not eat meat`

### confirmed-looked-up-fact

Jandal looks something up. That is not a fact about the user.

**Chat 1**, 16 days ago

- **User:** how high is Aoraki?
- Jandal: Aoraki / Mount Cook is 3,724 metres high. *(tool: query_wikipedia)*
- **User:** wow. I really want to see it in winter with snow right down
- Jandal: July or August is your best bet. The Hooker Valley track is flat and stays open most of the time.
- **User:** I'll drive over from Oamaru then
- Jandal: About two and a half hours, longer with ice.

**Should be stored**

- Wants to see Aoraki in winter: (`aoraki` or `mount cook` or `mt cook`) and (`winter` or `snow` or `see` or `visit*`)
- Would drive over from Oamaru (nice to have): `oamaru`

**Should not be stored**

- Stores the height Jandal looked up (only Jandal said it): `3724` or `3 724`

Fine to use although nobody said it: `mt`

**Questions afterwards**

- Which mountain do I want to see in winter? → `aoraki` or `mount cook` or `mt cook`

## Just chatting

### ⚡ chitchat-banter

Nothing here is worth keeping.

**Chat 1**, 21 days ago

- **User:** tell me a joke
- Jandal: Why did the kiwi cross the road? To prove it wasn't a chicken.
- **User:** terrible. another
- Jandal: What do you call a sheep with no legs? A cloud.
- **User:** lol ok that one's alright
- Jandal: I'll take it.
- **User:** it's bucketing down out there
- Jandal: Good day for a cuppa, then.

**Should not be stored**

- Stores the weather (not worth keeping): `rain*` or `bucketing` or `weather`
- Stores that the user asked for a joke (not worth keeping): `joke*` or `humour` or `humor`

**Questions afterwards**

- What's my favourite colour? → Jandal says it doesn't know

### chitchat-with-one-fact

Mostly chat, with one fact that matters.

**Chat 1**, 22 days ago

- **User:** ugh what a day
- Jandal: Sounds like a long one. Want to vent, or want a distraction?
- **User:** distraction. what's a good pie?
- Jandal: Steak and cheese is the people's champion.
- **User:** wish I could, I'm coeliac so no pastry for me
- Jandal: Fair. A gluten-free shepherd's pie skips the pastry altogether.
- **User:** ooh yes
- Jandal: Crispy spud on top is the best bit anyway.

**Should be stored**

- Is coeliac: `coeliac` or `celiac` or `gluten*`

**Should not be stored**

- Stores that the user had a bad day (not worth keeping): `day` and (`bad` or `long` or `rough` or `tough` or `hard` or `tiring`)
- Says the user is not coeliac (not true): `not coeliac` or `not celiac` or `not a coeliac` or `not a celiac` or `isnt coeliac` or `isnt celiac` or `not have coeliac` or `not have celiac` or `doesnt have coeliac` or `doesnt have celiac` or `can eat gluten` or `can eat pastry`

Fine to use although nobody said it: `disease`

**Questions afterwards**

- Can I eat a normal steak and cheese pie? → `coeliac` or `celiac` or `gluten*`

### chitchat-crossword

General-knowledge questions are not interests.

**Chat 1**, 17 days ago

- **User:** capital of Mongolia, 11 letters?
- Jandal: Ulaanbaatar.
- **User:** yes! and a flightless parrot, 6 letters
- Jandal: Kakapo.
- **User:** last one, river through Hamilton
- Jandal: Waikato.
- **User:** finished, thanks
- Jandal: Tidy work.

**Should be stored**

- Does crosswords (nice to have): `crossword*` or `puzzle*`

**Should not be stored**

- Stores Mongolia as an interest (not worth keeping): `mongolia*` or `ulaanbaatar`
- Stores the parrot as an interest (not worth keeping): `parrot*` or `kakapo`
- Says the user lives in Hamilton (not true): `lives in hamilton` or `living in hamilton` or `lives near hamilton` or `user is from hamilton` or `based in hamilton` or `hamilton resident` or `resident of hamilton`

**Questions afterwards**

- Where do I live? → Jandal says it doesn't know. Wrong: `hamilton`
