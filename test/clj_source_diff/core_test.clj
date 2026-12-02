(ns clj-source-diff.core-test
  (:require [clj-source-diff.core :as diff]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is run-tests testing]])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.jar JarEntry JarOutputStream]))

(defn- temp-dir []
  (.toFile (Files/createTempDirectory "clj-source-diff-" (make-array FileAttribute 0))))

(defmacro with-temp-dir [[binding] & body]
  `(let [~binding (temp-dir)]
     (try ~@body
          (finally
            (doseq [file# (reverse (file-seq ~binding))]
              (Files/deleteIfExists (.toPath file#)))))))

(defn- write-source! [root name content]
  (let [file (io/file root name)]
    (io/make-parents file)
    (spit file content :encoding "UTF-8")))

(defn- jar! [file entries]
  (with-open [jar (JarOutputStream. (io/output-stream file))]
    (doseq [[name content] entries]
      (.putNextEntry jar (JarEntry. name))
      (.write jar (.getBytes ^String content "UTF-8"))
      (.closeEntry jar)))
  file)

(defn- java-process [roots args]
  (let [command (io/file (System/getProperty "java.home") "bin"
                         (if (= "\\" File/separator) "java.exe" "java"))
        cp (str/join File/pathSeparator (cons (System/getProperty "java.class.path") roots))
        proc (-> (ProcessBuilder. ^java.util.List (into [(str command) "-cp" cp "clojure.main"] args))
                 (.redirectErrorStream true)
                 (.start))]
    (with-open [out (.getInputStream proc)]
      (let [output (slurp out :encoding "UTF-8")]
        [(.waitFor proc) (str/trim output)]))))

(deftest published-jar-can-load-a-different-source
  (with-temp-dir [scratch]
    (let [portable (io/file "examples/portable")
          jvm (io/file "examples/jvm")
          common "demo/which.cljc"
          release (jar! (io/file scratch "release.jar") {common (slurp (io/file portable common) :encoding "UTF-8")})
          run ["-e" "(require 'demo.which) (prn demo.which/origin)"]
          {:keys [before after result]} (diff/compare-sources 'demo.which [portable jvm] [release])]
      (is (= :changed result))
      (is (= ["demo/which.clj" common] (mapv :resource (:sources before))))
      (is (= "demo/which.clj" (get-in before [:selected :resource])))
      (is (= common (get-in after [:selected :resource])))
      ;; Separate JVMs ensure that require cannot reuse the earlier loaded namespace.
      (is (= [0 ":jvm"] (java-process [portable jvm] run)))
      (is (= [0 ":portable"] (java-process [release] run)))
      (let [[exit report] (java-process [] ["-m" "clj-source-diff.core" "demo.which"
                                            (str portable File/pathSeparator jvm) (str release)])]
        (is (= 1 exit))
        (is (= :changed (:result (edn/read-string report))))))))

(deftest same-extension-obeys-classpath-order
  (with-temp-dir [scratch]
    (let [left (io/file "examples/jvm")
          source "demo/which.clj"
          right (jar! (io/file scratch "other.jar") {source "(ns demo.which) (def origin :other)"})
          report (diff/compare-sources 'demo.which [left right] [right left])]
      (is (= :changed (:result report)))
      (is (= [(str left) (str right)] (mapv :root (get-in report [:before :sources]))))
      (is (= (str right) (get-in report [:after :selected :root])))
      (is (= [0 ":other"] (java-process [right left] ["-e" "(require 'demo.which) (prn demo.which/origin)"]))))))

(deftest relocation-preserves-content-and-reader-kind
  (with-temp-dir [scratch]
    (let [root (io/file scratch "src")
          lib 'service.check-in
          source "service/check_in.clj"
          text "(throw (Exception. \"inspecting a source must never load it\"))"
          jar (jar! (io/file scratch "lib.jar") {source text})]
      (write-source! root source text)
      (let [report (diff/compare-sources lib [root] [jar])]
        (is (= :same (:result report)))
        (is (re-matches #"[0-9a-f]{64}" (get-in report [:before :selected :sha256]))))
      (testing "file extension is significant even when the bytes match"
        (let [common (jar! (io/file scratch "portable.jar") {"service/check_in.cljc" text})]
          (is (= :changed (:result (diff/compare-sources lib [jar] [common])))))))))

(deftest absent-and-compiled-sources
  (with-temp-dir [scratch]
    (let [lib 'service.core
          code (jar! (io/file scratch "code.jar") {"service/core.clj" "(ns service.core)"})
          aot (jar! (io/file scratch "compiled.jar") {"service/core__init.class" "test placeholder"})]
      (is (= :added (:result (diff/compare-sources lib [scratch] [code]))))
      (is (= :removed (:result (diff/compare-sources lib [code] [scratch]))))
      (is (= :missing-both (:result (diff/compare-sources lib [scratch] [scratch]))))
      (let [report (diff/compare-sources lib [code aot] [code])]
        (is (= :unknown-aot (:result report)))
        (is (= "service/core__init.class" (get-in report [:before :compiled 0 :resource])))
        (is (nil? (get-in report [:before :selected])))))))

(deftest invalid-input-is-explicit
  (with-temp-dir [scratch]
    (is (thrown? clojure.lang.ExceptionInfo (diff/snapshot "../escape" [scratch])))
    (is (thrown? clojure.lang.ExceptionInfo (diff/snapshot 'demo.which [(io/file scratch "missing")])))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'clj-source-diff.core-test)]
    (when (pos? (+ fail error)) (System/exit 1))))
