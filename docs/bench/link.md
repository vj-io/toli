# Phone-to-phone link: measurements

Phones: OnePlus 10T (Android 15) and Samsung Galaxy A17 5G (Android 16), on USB power, screen on at the start of each series, Toli's foreground service running in section 1.
Both were on the same Wi-Fi, an iPhone hotspot on 2437 MHz (2.4 GHz) that at least one laptop used as well. Distance was not controlled; the signal to the hotspot was -43 to -51 dBm on the OnePlus and -52 to -71 dBm on the Samsung. Date: 17 December 2026.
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

- The channel choice depends on the phone that hosts. The OnePlus hosts better on 5 GHz next to a 2.4 GHz router. The Samsung answers about once per 100 ms there, so it is better on the router's channel.
- Android's flag for running two bands at once (`isDualBandSimultaneousSupported`) says false on both phones, so it does not tell them apart. Toli measures instead: the first crew link starts on the router's channel and tries 5 GHz once.
- A router on 5 GHz was not measured by us. Toli then asks for the router's own channel, which follows published measurements.
- Forced fallback: when the first channel asked for was one the phone refuses (5035 MHz), the group came up on 2437 MHz in 5 of 5 runs on each phone.

## 2. System dialogs and normal Wi-Fi

- No system dialog appeared when a group with known credentials was raised or joined. The window lists of both phones were sampled during all runs of section 1 and 10 earlier ones.
- Control: an ordinary Wi-Fi Direct invitation without credentials did raise the system's Wi-Fi dialog on each phone, and the same sampling saw it.
- The link needs one answer from the user, Android's own permission for nearby devices.
- Both phones kept their Wi-Fi address, and web requests through the normal Wi-Fi answered while the group was up.
