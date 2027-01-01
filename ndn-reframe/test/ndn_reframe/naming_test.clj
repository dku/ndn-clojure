(ns ndn-reframe.naming-test
  (:require [clojure.test :refer [deftest is]]
            [ndn-reframe.naming :as naming]))

(deftest name-uri
  (is (= "/spike/ring/api/notes/42"
         (naming/name-uri "/spike/ring" "/api/notes/42")))
  (is (= "/spike/ring/api/notes"
         (naming/name-uri "/spike/ring" "api/notes"))
      "path without leading slash gets one")
  (is (= "/spike/ring/api/notes"
         (naming/name-uri "/spike/ring/" "/api/notes"))
      "trailing slash on base is tolerated"))
