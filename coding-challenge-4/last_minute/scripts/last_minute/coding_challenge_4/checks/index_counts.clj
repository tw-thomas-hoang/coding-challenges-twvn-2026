(ns last-minute.coding-challenge-4.checks.index-counts
  "Rejects fast-changing counts in the index documents (`README.md`, `AGENTS.md`,
  `GLOSSARY.md`, `docs/extensions/README.md`): decision ranges such as ADRs `0001` through
  `0009`, heading-anchor counts, and test or assertion counts. Index documents name areas
  and link by topic; the counts belong to the command that prints them. Skips fenced code
  blocks. Pattern-based: it cannot recognise a count phrased another way."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def ^:private index-docs
  ["README.md" "AGENTS.md" "GLOSSARY.md" "docs/extensions/README.md"])

(def ^:private count-patterns
  [[#"(?i)\bADRs?\s+`?\d{4}`?\s+(?:through|to)\s+`?\d{4}`?" "decision range"]
   [#"(?i)`?\b\d+`?\s+heading anchors?\b" "heading-anchor count"]
   [#"(?i)\b\d+\s+(?:\w+\s+){0,2}tests?\s+(?:with|containing)\s+\d+\s+assertions?\b" "test count"]])

(defn- findings
  "Returns `[{:file :line :kind :text}]` for each count pattern found outside fenced code
  in the index document at `rel` under `root`; an absent file returns no findings."
  [root rel]
  (let [path (fs/path root rel)]
    (when (fs/exists? path)
      (loop [[line & more] (str/split-lines (slurp (str path)))
             n 1
             fenced? false
             acc []]
        (if (nil? line)
          acc
          (let [fence? (boolean (re-find #"^\s*(?:```|~~~)" line))
                hits (when-not (or fenced? fence?)
                       (keep (fn [[re kind]]
                               (when-let [m (re-find re line)]
                                 {:file rel :line n :kind kind :text (if (string? m) m (first m))}))
                             count-patterns))]
            (recur more (inc n) (if fence? (not fenced?) fenced?) (into acc hits))))))))

(defn main
  "Scans the index documents under `--root <dir>` (default: the working directory), prints
  each finding as `file:line: kind: text`, and exits 0 when none are found, 1 when any are
  found, or 2 on bad arguments or a missing root directory."
  [args]
  (let [root (cond
               (empty? args) "."
               (and (= 2 (count args)) (= "--root" (first args))) (second args)
               :else nil)]
    (if-not (and root (fs/directory? root))
      (do (binding [*out* *err*] (println "Usage: bb check:index-counts [--root <dir>]"))
          (System/exit 2))
      (let [all (mapcat #(findings root %) index-docs)]
        (doseq [{:keys [file line kind text]} all]
          (println (str file ":" line ": " kind ": " text)))
        (if (seq all)
          (do (println (str "FAIL: " (count all) " count(s) in index docs. Link by topic and drop the count."))
              (System/exit 1))
          (println (str "OK: no fast-changing counts in " (count index-docs) " index docs.")))))))
