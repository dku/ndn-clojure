(ns clj-ndn.name
  "NDN Names: a sequence of name components. Components are byte arrays;
  string helpers use UTF-8. Name TLV type 7, NameComponent type 8."
  (:require [clj-ndn.tlv :as tlv]))

(def NAME-TYPE 7)
(def COMP-TYPE 8)

(defn component
  "A generic name component from a string."
  ^bytes [s]
  (tlv/utf8 s))

(defn encode
  "Encode a Name TLV from a sequence of components (byte arrays or strings)."
  ^bytes [components]
  (tlv/tlv NAME-TYPE
           (apply tlv/cat-bytes
                  (map #(tlv/tlv COMP-TYPE %) components))))

(defn parse
  "Parse a Name TLV value into a vector of component byte arrays."
  [^bytes value]
  (mapv :value (tlv/walk value)))

(defn from-uri
  "Parse /a/b/c into components."
  [uri]
  (if (or (nil? uri) (= "" uri) (= "/" uri))
    []
    (->> (clojure.string/split (str uri) #"/")
         (remove empty?)
         (mapv tlv/utf8))))

(defn uri
  "Print components as /a/b/c (UTF-8; lossy for binary components)."
  [components]
  (str "/" (clojure.string/join "/"
                                 (map #(if (bytes? %) (tlv/utf8-str %) (str %))
                                      components))))

(defn- comp->bytes ^bytes [c]
  (if (bytes? c) c (tlv/utf8 (str c))))

(defn prefix-of?
  "True when prefix is a component-wise prefix of components. Components may
  be byte arrays or strings; comparison is by content."
  [prefix components]
  (let [p (mapv comp->bytes prefix)
        cs (mapv comp->bytes components)]
    (and (<= (count p) (count cs))
         (every? (fn [i]
                   (java.util.Arrays/equals ^bytes (nth p i)
                                            ^bytes (nth cs i)))
                 (range (count p))))))

(defn append
  "Append components (byte arrays or strings) to a name."
  [components & more]
  (into (vec components) more))

(defn component-at
  "The i-th component as a UTF-8 string (or nil)."
  [components i]
  (when-let [c (nth components i nil)]
    (if (bytes? c) (tlv/utf8-str c) (str c))))
