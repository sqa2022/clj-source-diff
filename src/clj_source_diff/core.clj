(ns clj-source-diff.core
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io File]
           [java.math BigInteger]
           [java.security MessageDigest]
           [java.util.jar JarFile]
           [java.util.regex Pattern]))

(defn- resource-base [lib]
  (let [name (str lib)]
    (when-not (re-matches #"[\p{L}\p{N}_-]+(?:\.[\p{L}\p{N}_-]+)*" name)
      (throw (ex-info "Expected a dotted namespace containing letters, digits, hyphens or underscores." {:lib lib})))
    (-> name (str/replace "." "/") (str/replace "-" "_"))))

(defn- sha256 [in]
  (let [digest (MessageDigest/getInstance "SHA-256")
        buf (byte-array 8192)]
    (loop []
      (let [n (.read ^java.io.InputStream in buf)]
        (when (pos? n)
          (.update digest buf 0 n)
          (recur))))
    (format "%064x" (BigInteger. 1 (.digest digest)))))

(defn- candidates [root names]
  (let [^File file (io/file root)
        describe (fn [name open-stream]
                   ;; AOT selection also depends on source/class timestamps.
                   ;; Record its presence without predicting the VM's choice.
                   (cond-> {:root (.getPath file) :resource name}
                     (not (str/ends-with? name ".class"))
                     (assoc :sha256 (with-open [in (open-stream)] (sha256 in)))))]
    (cond
      (.isDirectory file)
      (into {} (for [name names
                     :let [source (io/file file name)]
                     :when (.isFile source)]
                 [name (describe name #(io/input-stream source))]))

      (.isFile file)
      (with-open [jar (JarFile. file)]
        (into {} (for [name names
                       :let [entry (.getJarEntry jar name)]
                       :when (and entry (not (.isDirectory entry)))]
                   [name (describe name #(.getInputStream jar entry))])))

      :else (throw (ex-info "Classpath root does not exist." {:root (.getPath file)})))))

(defn snapshot
  "Inspect a JVM namespace in ordered directory or JAR roots, without evaluating it."
  [lib roots]
  (let [base (resource-base lib)
        source-names [(str base ".clj") (str base ".cljc")]
        class-name (str base "__init.class")
        indexed (mapv #(candidates % (conj source-names class-name)) roots)
        ;; The JVM searches *every* root for .clj before trying any .cljc.
        sources (into [] (mapcat (fn [name] (keep #(get % name) indexed))) source-names)
        compiled (into [] (keep #(get % class-name)) indexed)]
    (cond
      (seq compiled) {:status :aot-present :compiled compiled :sources sources}
      (seq sources) {:status :source :selected (first sources) :sources sources}
      :else {:status :missing :sources []})))

(defn- fingerprint [source]
  (select-keys source [:resource :sha256]))

(defn compare-sources
  "Compare what two source classpaths select for lib. Movement alone is unchanged."
  [lib before-roots after-roots]
  (let [before (snapshot lib before-roots)
        after (snapshot lib after-roots)
        states [(:status before) (:status after)]
        result (cond
                 (some #{:aot-present} states) :unknown-aot
                 (= states [:missing :missing]) :missing-both
                 (= :missing (first states)) :added
                 (= :missing (second states)) :removed
                 (= (fingerprint (:selected before)) (fingerprint (:selected after))) :same
                 :else :changed)]
    {:namespace (str lib) :result result :before before :after after}))

(defn- path-roots [classpath]
  (let [parts (str/split classpath (re-pattern (Pattern/quote File/pathSeparator)) -1)]
    (when (some str/blank? parts)
      (throw (ex-info "Use an explicit directory or JAR for each classpath entry." {})))
    parts))

(defn -main [& args]
  (if (= 3 (count args))
    (try
      (let [[lib before after] args
            report (compare-sources lib (path-roots before) (path-roots after))]
        (prn report)
        (case (:result report)
          :same nil
          (:added :removed :changed) (System/exit 1)
          (System/exit 2)))
      (catch Exception e
        (binding [*out* *err*] (prn {:error (.getMessage e) :details (ex-data e)}))
        (System/exit 2)))
    (do
      (binding [*out* *err*] (println "Usage: clj-source-diff NAMESPACE BEFORE_CLASSPATH AFTER_CLASSPATH"))
      (System/exit 2))))
