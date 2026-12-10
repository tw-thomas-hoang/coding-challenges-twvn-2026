(ns delivery.core.pricing)

(defn round-total-vnd [base surcharge]
  (* (quot (+ base surcharge 500) 1000) 1000))
