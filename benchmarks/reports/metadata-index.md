# Filtered search with a metadata index

Generated: 2026-12-19T00:05:39.735413Z

## Environment

- java.version: 26.0.1
- java.vm: OpenJDK 64-Bit Server VM 26.0.1
- os: Mac OS X 26.5.1 aarch64
- cpus: 10
- max_heap_mb: 10240
- jvm_args: [-Xmx10g, --enable-native-access=ALL-UNNAMED, --add-modules=jdk.incubator.vector]

## Parameters

- dataset: sift-128-euclidean
- rows: 1000000
- k: 10
- queries: 300
- warmup queries: 50
- efSearch: 100
- minRows (smallest graph segment): 5000
- open of the collection, with the index build of all segments (ms): 2669.923083

## Results

| filter keeps % | strategy | filter | recall@10 | p50 ms | p95 ms |
|---|---|---|---|---|---|
| 1 | EXACT | index | 1.0000 | 0.5073 | 0.6043 |
| 1 | EXACT | no index | 1.0000 | 33.7091 | 44.1576 |
| 1 | AUTO | index | 1.0000 | 0.5140 | 0.5436 |
| 1 | AUTO | no index | 1.0000 | 34.3865 | 45.3515 |
| 1 | IN_GRAPH | index | 1.0000 | 47.4682 | 54.6429 |
| 1 | IN_GRAPH | no index | 1.0000 | 85.6859 | 102.6195 |
| 1 | EXACT | index | 1.0000 | 0.5195 | 0.6300 |
| 1 | EXACT | no index | 1.0000 | 32.9793 | 38.2741 |
| 1 | AUTO | index | 1.0000 | 0.5027 | 0.5440 |
| 1 | AUTO | no index | 1.0000 | 32.9555 | 36.0403 |
| 1 | IN_GRAPH | index | 1.0000 | 47.5514 | 55.5338 |
| 1 | IN_GRAPH | no index | 1.0000 | 87.5014 | 107.3585 |
| 1 | EXACT | index | 1.0000 | 0.5212 | 0.7078 |
| 1 | EXACT | no index | 1.0000 | 32.6841 | 37.1264 |
| 1 | AUTO | index | 1.0000 | 0.5238 | 0.6503 |
| 1 | AUTO | no index | 1.0000 | 34.1065 | 49.0382 |
| 1 | IN_GRAPH | index | 1.0000 | 47.6689 | 56.8972 |
| 1 | IN_GRAPH | no index | 1.0000 | 88.5573 | 112.8353 |
| 2 | EXACT | index | 1.0000 | 0.9554 | 1.0820 |
| 2 | EXACT | no index | 1.0000 | 32.7272 | 43.6897 |
| 2 | AUTO | index | 1.0000 | 0.9635 | 1.1245 |
| 2 | AUTO | no index | 1.0000 | 34.3238 | 45.9802 |
| 2 | IN_GRAPH | index | 1.0000 | 35.1135 | 44.1315 |
| 2 | IN_GRAPH | no index | 1.0000 | 54.8738 | 72.2963 |
| 2 | EXACT | index | 1.0000 | 0.9548 | 1.1388 |
| 2 | EXACT | no index | 1.0000 | 32.4123 | 40.3399 |
| 2 | AUTO | index | 1.0000 | 1.0184 | 2.8386 |
| 2 | AUTO | no index | 1.0000 | 35.0281 | 52.8186 |
| 2 | IN_GRAPH | index | 1.0000 | 34.0240 | 46.8375 |
| 2 | IN_GRAPH | no index | 1.0000 | 50.6053 | 70.6530 |
| 2 | EXACT | index | 1.0000 | 1.0848 | 1.9415 |
| 2 | EXACT | no index | 1.0000 | 32.3394 | 37.2720 |
| 2 | AUTO | index | 1.0000 | 0.9698 | 1.3605 |
| 2 | AUTO | no index | 1.0000 | 33.3595 | 36.4826 |
| 2 | IN_GRAPH | index | 1.0000 | 34.4279 | 41.1878 |
| 2 | IN_GRAPH | no index | 1.0000 | 53.1584 | 70.1026 |
| 5 | EXACT | index | 1.0000 | 3.8098 | 4.2326 |
| 5 | EXACT | no index | 1.0000 | 31.3591 | 41.9301 |
| 5 | AUTO | index | 1.0000 | 5.0945 | 9.5375 |
| 5 | AUTO | no index | 0.9997 | 29.8615 | 41.3343 |
| 5 | IN_GRAPH | index | 0.9997 | 19.6700 | 23.0163 |
| 5 | IN_GRAPH | no index | 0.9997 | 31.4780 | 48.6128 |
| 5 | EXACT | index | 1.0000 | 4.6400 | 7.1329 |
| 5 | EXACT | no index | 1.0000 | 31.5862 | 37.6539 |
| 5 | AUTO | index | 1.0000 | 4.7697 | 8.6071 |
| 5 | AUTO | no index | 0.9997 | 36.2935 | 54.3289 |
| 5 | IN_GRAPH | index | 0.9997 | 19.0757 | 24.0717 |
| 5 | IN_GRAPH | no index | 0.9997 | 38.8456 | 55.7730 |
| 5 | EXACT | index | 1.0000 | 4.5477 | 7.8186 |
| 5 | EXACT | no index | 1.0000 | 31.5491 | 44.9500 |
| 5 | AUTO | index | 1.0000 | 4.5716 | 6.8225 |
| 5 | AUTO | no index | 0.9997 | 37.5291 | 51.9919 |
| 5 | IN_GRAPH | index | 0.9997 | 19.5503 | 25.3435 |
| 5 | IN_GRAPH | no index | 0.9997 | 37.5215 | 53.4983 |
| 10 | EXACT | index | 1.0000 | 8.8985 | 10.8471 |
| 10 | EXACT | no index | 1.0000 | 30.8712 | 35.6274 |
| 10 | AUTO | index | 1.0000 | 9.4552 | 15.2436 |
| 10 | AUTO | no index | 0.9997 | 25.0616 | 33.3581 |
| 10 | IN_GRAPH | index | 0.9997 | 12.7047 | 15.0965 |
| 10 | IN_GRAPH | no index | 0.9997 | 24.4910 | 34.9862 |
| 10 | EXACT | index | 1.0000 | 8.6156 | 11.8583 |
| 10 | EXACT | no index | 1.0000 | 30.9195 | 34.3856 |
| 10 | AUTO | index | 1.0000 | 9.5343 | 16.5090 |
| 10 | AUTO | no index | 0.9997 | 21.3575 | 38.5743 |
| 10 | IN_GRAPH | index | 0.9997 | 12.2451 | 18.3429 |
| 10 | IN_GRAPH | no index | 0.9997 | 23.0915 | 34.3834 |
| 10 | EXACT | index | 1.0000 | 9.2393 | 12.1858 |
| 10 | EXACT | no index | 1.0000 | 30.9198 | 34.5030 |
| 10 | AUTO | index | 1.0000 | 9.4930 | 13.3098 |
| 10 | AUTO | no index | 0.9997 | 23.7187 | 44.4676 |
| 10 | IN_GRAPH | index | 0.9997 | 12.2229 | 16.4978 |
| 10 | IN_GRAPH | no index | 0.9997 | 23.6549 | 41.4686 |
| 15 | EXACT | index | 1.0000 | 11.4898 | 13.8179 |
| 15 | EXACT | no index | 1.0000 | 30.8505 | 39.3705 |
| 15 | AUTO | index | 0.9993 | 9.9989 | 14.2120 |
| 15 | AUTO | no index | 0.9993 | 18.9374 | 30.7015 |
| 15 | IN_GRAPH | index | 0.9993 | 10.3042 | 13.1205 |
| 15 | IN_GRAPH | no index | 0.9993 | 18.1710 | 28.9287 |
| 15 | EXACT | index | 1.0000 | 10.1494 | 15.3389 |
| 15 | EXACT | no index | 1.0000 | 31.0011 | 37.8547 |
| 15 | AUTO | index | 0.9993 | 9.0370 | 15.8178 |
| 15 | AUTO | no index | 0.9993 | 17.5711 | 27.7856 |
| 15 | IN_GRAPH | index | 0.9993 | 10.1090 | 13.1473 |
| 15 | IN_GRAPH | no index | 0.9993 | 17.7981 | 25.9001 |
| 15 | EXACT | index | 1.0000 | 11.3008 | 14.6925 |
| 15 | EXACT | no index | 1.0000 | 30.8156 | 40.3355 |
| 15 | AUTO | index | 0.9993 | 9.1806 | 14.2006 |
| 15 | AUTO | no index | 0.9993 | 18.0379 | 30.1085 |
| 15 | IN_GRAPH | index | 0.9993 | 10.2362 | 14.1762 |
| 15 | IN_GRAPH | no index | 0.9993 | 17.9630 | 27.0272 |
| 20 | EXACT | index | 1.0000 | 9.8648 | 13.0308 |
| 20 | EXACT | no index | 1.0000 | 30.6549 | 35.0993 |
| 20 | AUTO | index | 0.9990 | 8.2763 | 11.2166 |
| 20 | AUTO | no index | 0.9990 | 14.5578 | 23.4153 |
| 20 | IN_GRAPH | index | 0.9990 | 6.2436 | 13.7333 |
| 20 | IN_GRAPH | no index | 0.9990 | 11.1891 | 18.3185 |
| 20 | EXACT | index | 1.0000 | 12.4215 | 16.7690 |
| 20 | EXACT | no index | 1.0000 | 30.7402 | 36.8141 |
| 20 | AUTO | index | 0.9990 | 6.9828 | 11.7045 |
| 20 | AUTO | no index | 0.9990 | 14.2154 | 24.3276 |
| 20 | IN_GRAPH | index | 0.9990 | 8.2839 | 11.6203 |
| 20 | IN_GRAPH | no index | 0.9990 | 14.7420 | 22.2618 |
| 20 | EXACT | index | 1.0000 | 13.3516 | 17.9918 |
| 20 | EXACT | no index | 1.0000 | 30.6515 | 34.1725 |
| 20 | AUTO | index | 0.9990 | 7.3088 | 12.3268 |
| 20 | AUTO | no index | 0.9990 | 14.6481 | 24.8575 |
| 20 | IN_GRAPH | index | 0.9990 | 6.9201 | 13.7574 |
| 20 | IN_GRAPH | no index | 0.9990 | 14.9434 | 24.1976 |
| 50 | EXACT | index | 1.0000 | 21.3230 | 28.4866 |
| 50 | EXACT | no index | 1.0000 | 30.9042 | 38.4574 |
| 50 | AUTO | index | 0.9957 | 4.2410 | 6.6398 |
| 50 | AUTO | no index | 0.9957 | 7.3943 | 13.4786 |
| 50 | IN_GRAPH | index | 0.9957 | 4.5429 | 8.0329 |
| 50 | IN_GRAPH | no index | 0.9957 | 6.8662 | 14.1770 |
| 50 | EXACT | index | 1.0000 | 20.7078 | 24.6100 |
| 50 | EXACT | no index | 1.0000 | 30.5036 | 40.5399 |
| 50 | AUTO | index | 0.9957 | 4.6769 | 6.6573 |
| 50 | AUTO | no index | 0.9957 | 7.8014 | 12.7170 |
| 50 | IN_GRAPH | index | 0.9957 | 3.9439 | 7.2162 |
| 50 | IN_GRAPH | no index | 0.9957 | 7.6643 | 14.4205 |
| 50 | EXACT | index | 1.0000 | 20.4266 | 24.6431 |
| 50 | EXACT | no index | 1.0000 | 31.0111 | 39.4195 |
| 50 | AUTO | index | 0.9957 | 4.7894 | 7.1882 |
| 50 | AUTO | no index | 0.9957 | 6.9846 | 14.8711 |
| 50 | IN_GRAPH | index | 0.9957 | 4.1900 | 6.0770 |
| 50 | IN_GRAPH | no index | 0.9957 | 7.1376 | 12.3066 |
| 90 | EXACT | index | 1.0000 | 33.1891 | 49.2885 |
| 90 | EXACT | no index | 1.0000 | 30.8340 | 48.3380 |
| 90 | AUTO | index | 0.9923 | 2.8972 | 5.1260 |
| 90 | AUTO | no index | 0.9923 | 5.1144 | 11.1373 |
| 90 | IN_GRAPH | index | 0.9923 | 3.0292 | 4.3098 |
| 90 | IN_GRAPH | no index | 0.9923 | 4.6628 | 8.9555 |
| 90 | EXACT | index | 1.0000 | 31.9575 | 41.0028 |
| 90 | EXACT | no index | 1.0000 | 30.7292 | 42.0973 |
| 90 | AUTO | index | 0.9923 | 3.2927 | 5.9527 |
| 90 | AUTO | no index | 0.9923 | 4.6035 | 8.4493 |
| 90 | IN_GRAPH | index | 0.9923 | 2.7728 | 4.0582 |
| 90 | IN_GRAPH | no index | 0.9923 | 5.0173 | 10.0201 |
| 90 | EXACT | index | 1.0000 | 31.8489 | 35.9328 |
| 90 | EXACT | no index | 1.0000 | 30.7013 | 38.5844 |
| 90 | AUTO | index | 0.9923 | 3.0330 | 4.7054 |
| 90 | AUTO | no index | 0.9923 | 4.6810 | 9.6751 |
| 90 | IN_GRAPH | index | 0.9923 | 2.8740 | 4.4798 |
| 90 | IN_GRAPH | no index | 0.9923 | 4.9135 | 8.5083 |

## Notes

- Metadata bucket = row % 100, an indexed field; the filter bucket < p keeps p% of the rows and does not depend on the vectors.
- index = Filters.lessThan, which the metadata index answers; no index = a lambda with the same result, which decodes the metadata of rows. Both run on the same collection, each filter in its own pass of all queries.
- Reference: the first strategy (EXACT by default) without the index. recall@k counts a hit when it is in the exact top k or its score is at least the exact k-th score (ties).
