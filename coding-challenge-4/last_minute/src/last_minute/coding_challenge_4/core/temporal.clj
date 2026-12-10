(ns last-minute.coding-challenge-4.core.temporal
  "Explicit date helpers and single board-on-or-before binary-search index (ADR 0003).
  Never reads the system clock."
  (:import [java.time LocalDate]
           [java.util Arrays]))

(set! *warn-on-reflection* true)

(defn parse-date ^LocalDate [^String s]
  (LocalDate/parse s))

(defn plus-days ^LocalDate [^LocalDate d ^long n]
  (.plusDays d n))

(defn on-or-after? [^LocalDate d ^LocalDate boundary]
  (not (.isBefore d boundary)))

;; Sorted LocalDate `dates` and aligned `boards` arrays; immutable by convention.
;; Raw construction does not enforce sorting or alignment; use make-board-index.
(defrecord BoardIndex [^"[Ljava.time.LocalDate;" dates ^objects boards])

(defn make-board-index
  "Builds a sorted array index over boards containing unique :effective-from (LocalDate) values.
  Duplicate effective dates are not expected in valid data folders (brief section 2.1)."
  ^BoardIndex [boards]
  (let [sorted (vec (sort-by :effective-from boards))
        n (count sorted)
        ^"[Ljava.time.LocalDate;" dates (make-array LocalDate n)
        ^objects vals-arr (object-array n)]
    (dotimes [i n]
      (let [b (nth sorted i)]
        (aset dates i ^LocalDate (:effective-from b))
        (aset vals-arr i b)))
    (->BoardIndex dates vals-arr)))

(defn board-on-or-before
  "Returns the latest board whose :effective-from is on or before query-date, or nil."
  [^BoardIndex index ^LocalDate query-date]
  (let [^"[Ljava.time.LocalDate;" dates (.dates index)
        pos (Arrays/binarySearch dates query-date)]
    (if (>= pos 0)
      (aget ^objects (.boards index) pos)
      (let [ins (- (- pos) 1)
            prev (dec ins)]
        (when (>= prev 0)
          (aget ^objects (.boards index) prev))))))
