# Phone-to-phone link: measurements

Phones: OnePlus 10T (Android 15) and Samsung Galaxy A17 5G (Android 16), on USB power, screen on at the start of each series, Toli's foreground service running in all sections.
Both were on the same Wi-Fi, an iPhone hotspot on 2437 MHz (2.4 GHz) that at least one laptop used as well. Distance was not controlled; the signal to the hotspot was -43 to -51 dBm on the OnePlus and -52 to -71 dBm on the Samsung. Dates: 17 and 18 December 2026.
Every value is the median of the runs, with the lowest and highest run in brackets. All times come from the phones' own clocks.

## 1. Radio only, plain TCP sockets

Wi-Fi Direct group with a name and passphrase known in advance. Echo: 64 bytes, 300 round trips per run. The transfer runs for 10 s from the joining phone to the host. Five runs per column.

| | OnePlus hosts, 5180 MHz | OnePlus hosts, 2437 MHz (router's channel) | Samsung hosts, 5180 MHz | Samsung hosts, 2437 MHz (router's channel) |
|---|---|---|---|---|
| Time to host, ms | 839 (674 to 1478) | 592 (544 to 641) | 219 (180 to 265) | 222 (189 to 388) |
| Time to join, ms | 2502 (771 to 5676) | 1294 (699 to 2901) | 2208 (1635 to 2284) | 1212 (1070 to 2097) |
| Echo, idle: median, ms | 3.9 (3.7 to 4.7) | 6.7 (5.4 to 9.0) | 102.5 (102.4 to 102.5) | 16.5 (11.2 to 29.7) |
| Echo, idle: p95, ms | 19 (13 to 23) | 49 (35 to 55) | 107 (105 to 107) | 140 (121 to 147) |
| Echo, idle: max, ms | 31 (29 to 58) | 127 (95 to 281) | 210 (206 to 299) | 299 (208 to 373) |
| Echo during a transfer: median, ms | 20.6 (19.8 to 22.4) | 69.4 (56.8 to 79.0) | 102.6 (102.5 to 102.6) | 14.0 (6.2 to 19.0) |
| Echo during a transfer: p95, ms | 90 (85 to 91) | 210 (196 to 226) | 599 (524 to 736) | 620 (562 to 692) |
| Echo during a transfer: max, ms | 128 (108 to 176) | 330 (251 to 655) | 1222 (1025 to 1324) | 1840 (901 to 2521) |
| Throughput, Mbps | 221 (215 to 229) | 27 (26 to 29) | 22 (19 to 30) | 27 (23 to 38) |
| Router ping during the transfer, host: median, ms | 31 (24 to 34) | 50 (42 to 61) | 66 (43 to 96) | 64 (33 to 82) |
| Router ping during the transfer, joiner: median, ms | 93 (63 to 126) | 64 (47 to 73) | 32 (20 to 37) | 55 (39 to 80) |
| Router pings answered, host and joiner | 297 of 300 | 298 of 300 | 293 of 300 | 299 of 300 |
| Web request on the host during the transfer, ms | 329 (257 to 598) | 416 (305 to 742) | 841 (717 to 1816) | 718 (361 to 1164) |

Router ping with no group, one run of 40 before each column: median 13 to 34 ms.

What this says:

- The channel choice depends on the phone that hosts. The OnePlus hosts better on 5 GHz next to a 2.4 GHz router. The Samsung answers about once per 100 ms there, and on this day it was better on the router's channel. On the next day it answered just as slowly on the router's channel, see section 3.
- Android's flag for running two bands at once (`isDualBandSimultaneousSupported`) says false on both phones, so it does not tell them apart. Toli measures instead: the first crew link starts on the router's channel and tries 5 GHz once.
- A router on 5 GHz was not measured by us. Toli then asks for the router's own channel, which follows published measurements.
- Forced fallback: when the first channel asked for was one the phone refuses (5035 MHz), the group came up on 2437 MHz in 5 of 5 runs on each phone.

## 2. System dialogs and normal Wi-Fi

- No system dialog appeared when a group with known credentials was raised or joined. The window lists of both phones were sampled during all runs of section 1 and 10 earlier ones.
- Control: an ordinary Wi-Fi Direct invitation without credentials did raise the system's Wi-Fi dialog on each phone, and the same sampling saw it.
- The link needs one answer from the user, Android's own permission for nearby devices.
- Both phones kept their Wi-Fi address, and web requests through the normal Wi-Fi answered while the group was up.

## 3. Pairing, end to end

The real engine (commit c76ae10, debug build) and the real connector, started from the text of the QR code. The host answered yes by itself, so the time a person needs for comparing the four digits comes on top. Times run from the start of the join on the joining phone.

| | OnePlus hosts, 5805 MHz, 3 runs | Samsung hosts, 2437 MHz, 2 runs |
|---|---|---|
| Until the first path carries data, ms | 602 (182 to 1165) | 228 and 588 |
| Until Wi-Fi Direct carries data, ms | 3010 (2361 to 6421) | 1857 and 2025 |
| Echo through the engine, 200 round trips: median, ms | 19.3 (18.3 to 21.6) | 102 and 103 |
| Plain socket on the same path, 200 round trips: median, ms | 4.8 (3.4 to 5.6) | 102 and 102 |
| Throughput through the engine, joiner to host, Mbps | 200 (199 to 214) | 4.0 and 4.7 |

- The first path was the normal Wi-Fi in all 5 runs. Wi-Fi Direct then takes over without a break in the session.
- Five earlier runs with the OnePlus as host (engine 23ce467): first path 1123 ms (406 to 1829), Wi-Fi Direct 1829 ms (957 to 5394). During these runs the window lists of both phones were sampled 1579 times and no new window appeared.
- The normal Wi-Fi kept its address on both phones in every run, and a web request over it answered each time.
- The Samsung as host was much slower here than in section 1 on the same channel, over a plain socket too, so the engine is not the cause. A third group on that day showed the same: plain echo 102 to 103 ms and 4.8 to 5.4 Mbps in 3 runs. The low-latency Wi-Fi lock that Toli holds during a job made no difference (1 run with it, 2 without). The reason is not known. Let the OnePlus host when there is a choice.
- The engine adds about 15 ms to the median echo in this debug build. Pauses between packets explain little of it: with the OnePlus as host, a plain socket that waits 10 ms before each round trip had a median of 6.3 to 7.0 ms, and the engine had 21.8 to 23.7 ms (4 runs of 100 each, commit 45880cf).

Plain sockets over the normal Wi-Fi with the foreground service running, 3 runs per direction:

| | OnePlus to Samsung | Samsung to OnePlus |
|---|---|---|
| Echo, 100 round trips: median, ms | 11.4 (9.7 to 11.9) | 12.7 (12.4 to 15.4) |
| Throughput, Mbps | 15.8 (10.6 to 16.0) | 17.0 (12.5 to 20.1) |

So with the Samsung as host the normal Wi-Fi was the better path on that day. Toli prefers Wi-Fi Direct whenever it is up and does not compare the two.

## 4. Losing a path

The Samsung sends numbered small messages every 20 ms to the OnePlus, which hosts. A pause is the longest time without a small message at the receiver near the cut. In the first three rows a 5 MB blob starts 100 ms before the cut.

| What ends | Runs | Longest pause, ms | Blob complete after the cut, ms |
|---|---|---|---|
| Nothing (comparison) | 6 | 118 (104 to 135) | 248 (134 to 304) |
| The Wi-Fi Direct connection | 3 | 241 (0 to 704) | 445 (260 to 919) |
| The Wi-Fi Direct group | 3 | 201 (198 to 333) | 47 (34 to 161) |
| The normal Wi-Fi path, while Wi-Fi Direct is still away | 2 | 316 and 828 | 563 and 5583 |
| Wi-Fi switched off for about 4.3 s on the joining phone, both paths gone | 2 | 6599 and 7480 | no blob |
| Wi-Fi switched off for about 4.3 s on the hosting phone, both paths gone | 5 | 7131 (6383 to 16175) | no blob |

- All 8060 numbered messages of these 13 streams arrived once and in order, and all 15 blobs arrived whole with the right hash.
- "0" means no pause over 100 ms was seen.
- Android needs a moment to remove a group. The blob was then probably complete before the group was really gone, so that row shows the change of path and not a resumed blob.
- In a third run Wi-Fi Direct was back before the normal Wi-Fi path was cut. That cut changed nothing: the pause was 104 ms.
- After Wi-Fi came back on the hosting phone, data went over the normal Wi-Fi first. Wi-Fi Direct followed 1 to 14 s later (5 runs). Dropping the old channel from later tries did not shorten this (3 of the 5 runs), so that change was taken out again. On the joining phone Wi-Fi Direct was the first path to return.
- Both phones rejoined their network after every switch.

## 5. App killed and started again

The app is stopped by force on one phone and started 2 s later; then it goes back to its crew without a new code. Three runs each, counted from the resume call.

| | Samsung (joined) | OnePlus (hosts) |
|---|---|---|
| Until the first path carries data, ms | 438 (326 to 580) | 1350 (766 to 2152) |
| Until Wi-Fi Direct carries data, ms | 504 (326 to 580) | 4464 (1758 to 6955) |

The other phone sees the old session end and a new one begin. Messages that were waiting in the killed app are not part of this test; the crew's job log is what brings a job back.

## 6. The channel trial

On the first crew link next to a 2.4 GHz router, the hosting phone measures the router's channel, then tries 5 GHz once and keeps the better one. One trial per phone:

| Host | Router's channel: echo, throughput | 5 GHz: echo, throughput | Kept |
|---|---|---|---|
| OnePlus | 36 ms, 20 Mbps | 30 ms, 64 Mbps | 5 GHz |
| Samsung | 27 ms, 30 Mbps | 101 ms, 15 Mbps | router's channel |

The normal Wi-Fi carried the session during both trials.

## Not measured

A router on 5 GHz, a crew of three phones, iQOO and vivo phones, a phone with a VPN, and the link with the screen off. The scanner was checked on the Samsung only as far as the camera: it opened, delivered pictures and was released when another screen covered it. Reading a code from another phone's screen was not tried.
