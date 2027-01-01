(ns ndn-reframe.naming
  "Pure name construction shared by Clojure and ClojureScript.

  The Clojure side (ndn-ring.core/name-for) builds byte-array components; this
  namespace builds URI strings for the browser side. Both produce the same
  names for the same inputs."
  (:require [clojure.string :as str]))

(defn name-uri
  "Join a base prefix and a route path into an NDN name URI.
  (name-uri \"/spike/ring\" \"/api/notes/42\")
  => \"/spike/ring/api/notes/42\""
  [base path]
  (let [base (if (str/ends-with? base "/") (subs base 0 (dec (count base))) base)]
    (str base (if (str/starts-with? path "/") path (str "/" path)))))

(defn params-component
  "Optional convention: an extra component for POST-style requests."
  [suffix]
  (str "/" suffix))
