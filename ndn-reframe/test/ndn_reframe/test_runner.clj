(ns ndn-reframe.test-runner
  (:require [clojure.test :as t]
            [ndn-reframe.naming-test]))

(defn -main [& _]
  (let [{:keys [fail error]} (t/run-tests 'ndn-reframe.naming-test)]
    (shutdown-agents)
    (System/exit (if (and (zero? fail) (zero? error)) 0 1))))
