# 생성 샘플 (PDF 는 저장소에 올리지 않는다)

`b-generate.js`·`c-interference.js` 가 업로드할 파일. `make-samples.py` 가 운영 분포에 맞춰 12개(약 70MB)를 만든다:

```
python3 loadtest/k6/samples/make-samples.py --src <텍스트 PDF 몇 개가 있는 폴더>
# → samples/*.pdf, samples/manifest.json, 그리고 -e SAMPLES=... 가중치 문자열 출력
```

기본 세트(가중치 = 생성 100건 중 몇 건, 운영 페이지 구간 비율):

| 파일 | 쪽 | 경로 | 가중치 |
|---|---|---|---|
| s01_photo3 · s02_slides5 · s12_scan5(5MB, 다운샘플) | 3·5·5 | 통째 | 12·13·5 |
| s03_notes8 · s04_scan9 | 8·9 | 통째(창 2) | 10·8 |
| s05_lecture13 · s06_slides17 | 13·17 | 클러스터 k 2·3 | 14·10 |
| s07_deck21 · s08_book29 | 21·29 | 클러스터 k 4·6 | 8·6 |
| s09_heavy45 · s11_long61 · s10_long85 | 45·61·85 | 클러스터 k 10·14·17 | 6·5·3 |

```
-e SAMPLES=samples/s01_photo3.pdf:12,samples/s02_slides5.pdf:13,samples/s12_scan5.pdf:5,samples/s03_notes8.pdf:10,samples/s04_scan9.pdf:8,samples/s05_lecture13.pdf:14,samples/s06_slides17.pdf:10,samples/s07_deck21.pdf:8,samples/s08_book29.pdf:6,samples/s09_heavy45.pdf:6,samples/s11_long61.pdf:5,samples/s10_long85.pdf:3
```

`./ops/loadtest.sh run` 이 이 폴더째 k6 서버로 보낸다. k6 는 VU 마다 샘플 전부를 메모리에 올리므로(약 70MB × VU) 동시 생성 16 이면 1GB 남짓 — k6 서버 c7g.large(4GB) 안.

운영 생성 입력(2026-10-06, 30일): PDF 97%, 평균 5.7MB·최대 30MB. 기본 이름은 `samples/sample.pdf` 이고
여러 개면 `-e SAMPLES=samples/a.pdf,samples/b.pdf` 로 돌아가며 쓴다.

**페이지 수가 호출 수를 정한다**(바이트가 아니라). 전사 창은 5페이지·1페이지 겹침 → PDF 가 5장이면 전사 1회, 그 뒤 4장마다 1회.
창(청크)이 3개 미만, 즉 **9페이지 이하면 클러스터링 없이 통째 생성 1회**(개념 추출·임베딩 없음) — 운영 잡의 약 49%가 이 경로다(2026-10-07, 14일).
10페이지 이상이면 개념 추출 1회 + 청크마다 임베딩 1회 + 클러스터(≈청크−1)마다 생성 1회. 운영 슬라이스 p50 3·p90 10·최대 30.

권장 구성: 짧은 것(≤9쪽)과 긴 것(17~37쪽) 반반, 바이트는 1~6MB 안팎. 같은 파일을 반복 올려도 전사가 생략되지 않도록 loadtest 는
`PDF_TRANSCRIBE_CACHE_ENABLED=false` 로 둔다(infra tfvars) — 켜져 있으면 두 번째 건부터 전사 호출이 0이 된다.
