(ns clj-ndn.test-runner
  (:require [clojure.test :as t]
            [clj-ndn.tlv-test]
            [clj-ndn.name-test]
            [clj-ndn.security-test]
            [clj-ndn.packet-test]
            [clj-ndn.lp-test]
            [clj-ndn.stream-test]
            [clj-ndn.producer-consumer-test]
            [clj-ndn.segmented-test]
            [clj-ndn.trust-test]))

(defn -main [& _]
  (let [{:keys [fail error]}
        (apply t/run-tests '[clj-ndn.tlv-test
                             clj-ndn.name-test
                             clj-ndn.security-test
                             clj-ndn.packet-test
                             clj-ndn.lp-test
                             clj-ndn.stream-test
                             clj-ndn.producer-consumer-test
                             clj-ndn.segmented-test
                             clj-ndn.trust-test])]
    (shutdown-agents)
    (System/exit (if (and (zero? fail) (zero? error)) 0 1))))
