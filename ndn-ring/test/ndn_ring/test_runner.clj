(ns ndn-ring.test-runner
  (:require [clojure.test :as t]
            [ndn-ring.core-test]
            [ndn-ring.e2e-test]))

(defn -main [& _]
  (let [{:keys [fail error]}
        (apply t/run-tests '[ndn-ring.core-test ndn-ring.e2e-test])]
    (shutdown-agents)
    (System/exit (if (and (zero? fail) (zero? error)) 0 1))))
