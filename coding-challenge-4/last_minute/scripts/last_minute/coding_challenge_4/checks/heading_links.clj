(ns last-minute.coding-challenge-4.checks.heading-links
  "Checks local inline Markdown link targets and #heading anchors in existing README.md,
  AGENTS.md, GLOSSARY.md, and docs/**/*.md. Skips fenced code blocks and single-backtick
  inline code; does not implement a full Markdown parser."
  (:require [babashka.fs :as fs]
            [clojure.string :as str])
  (:import [java.net URLDecoder]
           [java.nio.charset StandardCharsets]))

(def ^:private fence-re #"^(`{3,}|~{3,})")
(def ^:private heading-re #"^#{1,6}\s+(.+?)\s*$")
(def ^:private link-re #"(?<!!)\[[^\]]+\]\(([^)]+)\)")

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- parse-args [args]
  (cond
    (empty? args) {:root (str (fs/canonicalize "."))}
    (and (= 2 (count args)) (= "--root" (first args)) (not (str/blank? (second args))))
    {:root (str (fs/absolutize (second args)))}
    :else {:error "Usage: bb check:heading-links [--root <dir>]"}))

(defn- strip-inline-code [line]
  (str/replace line #"`[^`]*`" ""))

(defn- slugify-github [heading]
  (let [s (-> heading
              str/trim
              (str/replace #"\s+#+\s*$" "")
              (str/replace #"\[([^\]]+)\]\([^)]+\)" "$1")
              (str/replace #"[`*_~]" "")
              str/lower-case)
        cleaned (apply str (filter #(or (Character/isLetterOrDigit ^char %)
                                        (= % \space)
                                        (= % \-)
                                        (= % \_))
                                   s))]
    (-> cleaned
        str/trim
        (str/replace #"\s+" "-"))))

(defn- update-fence-state [in-fence fence-char line]
  (let [stripped (str/triml line)]
    (if-let [m (re-find fence-re stripped)]
      (let [marker (first (second m))]
        (cond
          (not in-fence) [true marker true]
          (= marker fence-char) [false nil true]
          :else [in-fence fence-char false]))
      [in-fence fence-char false])))

(defn- collect-headings [path]
  (let [lines (str/split-lines (slurp path))]
    (loop [remaining lines
           in-fence false
           fence-char nil
           counts {}
           anchors #{}]
      (if (empty? remaining)
        anchors
        (let [line (first remaining)
              [next-in next-char toggled?] (update-fence-state in-fence fence-char line)]
          (if (or toggled? next-in)
            (recur (rest remaining) next-in next-char counts anchors)
            (if-let [m (re-matches heading-re line)]
              (let [base (slugify-github (second m))]
                (if (str/blank? base)
                  (recur (rest remaining) next-in next-char counts anchors)
                  (if (contains? counts base)
                    (let [n (inc (get counts base))]
                      (recur (rest remaining) next-in next-char
                             (assoc counts base n)
                             (conj anchors (str base "-" n))))
                    (recur (rest remaining) next-in next-char
                           (assoc counts base 0)
                           (conj anchors base)))))
              (recur (rest remaining) next-in next-char counts anchors))))))))

(defn- decode-fragment [fragment]
  (-> (URLDecoder/decode fragment StandardCharsets/UTF_8)
      str/lower-case))

(defn run-check
  "Checks local link targets and heading anchors in existing README.md, AGENTS.md,
  GLOSSARY.md, and docs/**/*.md under `root-dir`. Returns 0 on pass, 1 on defects,
  or 2 on invalid root or no selected Markdown files."
  [root-dir]
  (let [root (fs/path root-dir)]
    (if-not (fs/directory? root)
      (do
        (errln (str "ERROR: root directory not found: " root-dir))
        2)
      (let [readme-md (fs/path root "README.md")
            agents-md (fs/path root "AGENTS.md")
            glossary-md (fs/path root "GLOSSARY.md")
            docs-dir (fs/path root "docs")
            files (cond-> []
                    (fs/regular-file? readme-md) (conj (str (fs/normalize readme-md)))
                    (fs/regular-file? agents-md) (conj (str (fs/normalize agents-md)))
                    (fs/regular-file? glossary-md) (conj (str (fs/normalize glossary-md)))
                    (fs/directory? docs-dir) (into (->> (concat (fs/glob docs-dir "*.md")
                                                                (fs/glob docs-dir "**/*.md"))
                                                        (map #(str (fs/normalize %)))
                                                        distinct
                                                        sort)))]
        (if (empty? files)
          (do
            (errln (str "ERROR: no Markdown files found under " (str (fs/absolutize root)) " (checked README.md, AGENTS.md, GLOSSARY.md, and docs/**/*.md)."))
            2)
          (let [heading-cache (atom {})
                get-headings (fn [p]
                               (let [norm (str (fs/normalize p))]
                                 (if-let [cached (get @heading-cache norm)]
                                   cached
                                   (let [hs (collect-headings norm)]
                                     (swap! heading-cache assoc norm hs)
                                     hs))))
                errors (atom [])
                link-count (atom 0)
                anchor-count (atom 0)]
            (doseq [path files]
              (let [rel-path (str (fs/relativize root path))
                    lines (str/split-lines (slurp path))]
                (loop [indexed (map-indexed vector lines)
                       in-fence false
                       fence-char nil]
                  (when (seq indexed)
                    (let [[idx line] (first indexed)
                          lineno (inc idx)
                          [next-in next-char toggled?] (update-fence-state in-fence fence-char line)]
                      (when-not (or toggled? next-in)
                        (let [scan-line (strip-inline-code line)]
                          (doseq [[_ raw] (re-seq link-re scan-line)]
                            (let [trimmed (str/trim raw)
                                  without-title (if (and (str/includes? trimmed " ")
                                                         (not (str/starts-with? trimmed "<")))
                                                  (first (str/split trimmed #" " 2))
                                                  trimmed)
                                  raw-target (-> without-title
                                                 (str/replace #"^<" "")
                                                 (str/replace #">$" ""))]
                              (when-not (or (str/blank? raw-target)
                                            (str/starts-with? raw-target "http://")
                                            (str/starts-with? raw-target "https://")
                                            (str/starts-with? raw-target "mailto:"))
                                (swap! link-count inc)
                                (let [[target-file fragment] (if (str/includes? raw-target "#")
                                                               (str/split raw-target #"#" 2)
                                                               [raw-target ""])
                                      resolved (if (str/blank? target-file)
                                                 path
                                                 (str (fs/normalize (fs/path (fs/parent path) target-file))))]
                                  (if-not (fs/exists? resolved)
                                    (swap! errors conj
                                           (str "BROKEN LINK in " rel-path ":" lineno ": '" raw-target "' does not resolve to an existing file or directory."))
                                    (when-not (str/blank? fragment)
                                      (swap! anchor-count inc)
                                      (let [decoded (decode-fragment fragment)]
                                        (if-not (and (fs/regular-file? resolved)
                                                     (str/ends-with? resolved ".md"))
                                          (swap! errors conj
                                                 (str "BROKEN ANCHOR in " rel-path ":" lineno ": '" raw-target "' points to a non-Markdown target."))
                                          (let [target-anchors (get-headings resolved)]
                                            (when-not (contains? target-anchors decoded)
                                              (let [target-rel (str (fs/relativize root resolved))]
                                                (swap! errors conj
                                                       (str "BROKEN ANCHOR in " rel-path ":" lineno ": '#" fragment "' not found in " target-rel ".")))))))))))))))
                      (recur (rest indexed) next-in next-char))))))
            (if (seq @errors)
              (do
                (doseq [err @errors]
                  (errln err))
                (errln (str "FAIL: " (count @errors) " link/anchor error(s) across " (count files) " file(s). Fix the target path or heading slug and rerun."))
                1)
              (do
                (println (str "OK: checked " @link-count " local link(s) and " @anchor-count " heading anchor(s) across " (count files) " file(s)."))
                0))))))))

(defn main
  "Runs local link and anchor checks using `args` ([] or [\"--root\" dir]).
  Returns normally on success; exits 2 for invalid args or with the failing check code."
  [args]
  (let [{:keys [root error]} (parse-args args)]
    (if error
      (do (errln error)
          (System/exit 2))
      (let [code (run-check root)]
        (when-not (zero? code)
          (System/exit code))))))
