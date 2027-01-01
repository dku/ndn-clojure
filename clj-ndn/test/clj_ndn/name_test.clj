(ns clj-ndn.name-test
  (:require [clojure.test :refer [deftest is]]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(deftest uri-and-prefix
  (let [comps (name/from-uri "/spike/clj/v1")]
    (is (= 3 (count comps)))
    (is (= "/spike/clj/v1" (name/uri comps)))
    (is (= "/spike/clj/v1" (name/uri ["spike" "clj" "v1"])) "strings print too")
    (is (name/prefix-of? (name/from-uri "/spike") comps))
    (is (name/prefix-of? (name/from-uri "/spike/clj") comps))
    (is (name/prefix-of? ["spike" "clj"] comps) "mixed string prefix matches bytes")
    (is (not (name/prefix-of? (name/from-uri "/spike/clj/v1/x") comps)))
    (is (not (name/prefix-of? (name/from-uri "/spike/x") comps)))))

(deftest encode-parse-roundtrip
  (let [comps (name/from-uri "/spike/clj")
        encoded (name/encode comps)
        {:keys [value]} (tlv/read-tlv encoded 0)]
    (is (= "/spike/clj" (name/uri (name/parse value))))))

(deftest append-and-component-at
  (let [comps (name/from-uri "/a")
        more (name/append comps "b" (tlv/utf8 "c"))]
    (is (= "/a/b/c" (name/uri more)))
    (is (= "b" (name/component-at more 1)))))
