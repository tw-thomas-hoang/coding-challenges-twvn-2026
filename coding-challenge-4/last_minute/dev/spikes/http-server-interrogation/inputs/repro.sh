#!/usr/bin/env bash
# Usage: P=<port> bash repro.sh   (server: clojure -M -m last-minute.coding-challenge-4.ext.http-server serve 0 ../data)
# Each block uses its own Quảng Nam hub-day (motorbike cap 20 kg) so blocks are independent on a fresh server.
cd "$(dirname "$0")" && . ./lib.sh
HS() { run "$B/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=$1&now_epoch_s=$2"; }

echo "## F1 over-allocation: caller clock jumps forward"
post /holds '{"hold_id":"fut-A","account_id":"shop-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-20","weight_g":20000,"now_epoch_s":1751241600}'
post /holds '{"hold_id":"fut-B","account_id":"shop-B","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-20","weight_g":20000,"now_epoch_s":1751341600}'
post /holds/book '{"hold_id":"fut-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-20","now_epoch_s":1751241610}'
post /holds/book '{"hold_id":"fut-B","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-20","now_epoch_s":1751341601}'
HS 2025-06-20 1751341602

echo "## F1b over-allocation: negative now books an expired, re-sold hold"
post /holds '{"hold_id":"neg-A","account_id":"shop-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-21","weight_g":20000,"now_epoch_s":1751241600}'
post /holds '{"hold_id":"neg-C","account_id":"shop-C","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-21","weight_g":20000,"now_epoch_s":1751242600}'
post /holds/book '{"hold_id":"neg-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-21","now_epoch_s":-1}'
post /holds/book '{"hold_id":"neg-C","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-21","now_epoch_s":1751242601}'
HS 2025-06-21 1751242602

echo "## F2 over-allocation: day-string aliases of one calendar day"
for d in "2025-06-25" "+02025-06-25" "+002025-06-25" "+0000002025-06-25"; do
  post /holds "{\"hold_id\":\"day-$d\",\"account_id\":\"acct-$d\",\"vehicle\":\"motorbike\",\"hub\":\"Quảng Nam\",\"day\":\"$d\",\"weight_g\":20000,\"now_epoch_s\":1751241600}"
  post /holds/book "{\"hold_id\":\"day-$d\",\"vehicle\":\"motorbike\",\"hub\":\"Quảng Nam\",\"day\":\"$d\",\"now_epoch_s\":1751241602}"
done
HS 2025-06-25 1751241603; HS %2B02025-06-25 1751241603

echo "## F3 hang: /quote-preview with missing or non-string order_id (AssertionError)"
post /quote-preview '{"created_at":"2025-06-30","weight_g":1500}'
post /quote-preview '{"order_id":42,"created_at":"2025-06-30"}'

echo "## F4 empty reply: malformed JSON, missing/mistyped now/day/hub, overflow, bad /hub-state params"
post /holds '{"vehicle":"motorbike",'
post /holds '{"hold_id":"m-now","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-12","weight_g":1000}'
post /holds '{"hold_id":"m-day","vehicle":"motorbike","hub":"Quảng Nam","weight_g":1000,"now_epoch_s":1751241600}'
post /holds '{"hold_id":"t-nows","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-14","weight_g":1000,"now_epoch_s":"1751241600"}'
post /holds '{"hold_id":"t-hubn","vehicle":"motorbike","hub":42,"day":"2025-06-14","weight_g":1000,"now_epoch_s":1751241600}'
post /holds '{"hold_id":"t-nowmax","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-14","weight_g":1000,"now_epoch_s":9223372036854775807}'
run "$B/quote-preview"
run "$B/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-12"
run "$B/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&now_epoch_s=1751241602"

echo "## F5 null/reused hold_id answers 201 held without reserving"
post /holds '{"account_id":"shop-A","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-12","weight_g":3000,"now_epoch_s":1751241600}'
post /holds '{"account_id":"shop-B","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-12","weight_g":7000,"now_epoch_s":1751241601}'
HS 2025-06-12 1751241602

echo "## F6 release of a mistyped hold_id answers 200 released"
post /holds '{"hold_id":"rel-abc","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-26","weight_g":20000,"now_epoch_s":1751241600}'
post /holds/release '{"hold_id":"rel-abd","vehicle":"motorbike","hub":"Quảng Nam","day":"2025-06-26","now_epoch_s":1751241601}'
HS 2025-06-26 1751241602

echo "## F7 raw UTF-8 Vietnamese query decoded as Latin-1"
run --globoff "$B/hub-state?vehicle=motorbike&hub=Quảng%20Nam&day=2025-06-26&now_epoch_s=1751241602"
