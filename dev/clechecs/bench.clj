(ns clechecs.bench
  "Search speed: nodes per second and depth reached in one second from the
  start position and Kiwipete. Run with `clojure -Srepro -M:dev -m clechecs.bench`."
  (:require [clechecs.position :as p]
            [clechecs.engine.board :as b]
            [clechecs.engine.search :as s]))

(def positions
  [["start" "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"]
   ["kiwipete" "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"]])

(defn- run [fen ms]
  (s/search! (b/from-position (p/parse-fen fen)) {:time-ms ms}))

(defn -main [& _]
  ;; warm the JIT so the measured runs see compiled code
  (doseq [[_ fen] positions] (run fen 1000))
  (doseq [[name fen] positions]
    (let [{:keys [nodes depth time-ms]} (run fen 1000)]
      (println (format "%-9s depth %2d  nodes %9d  time %4d ms  %,d nodes/s"
                       name depth nodes time-ms
                       (long (/ (* 1000.0 (double nodes)) (max 1 (long time-ms))))))))
  (shutdown-agents))
