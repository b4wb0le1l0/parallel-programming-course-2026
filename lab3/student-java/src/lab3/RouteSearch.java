package lab3;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

// Элемент индекса хранит время вылета в старших 32 битах и flightId в младших.
public class RouteSearch {
    final Schedule s;
    final long[][] outgoing, pairs;
    final int[] prices, arrivals, destinations;

    RouteSearch(Schedule schedule) {
        s = schedule;
        int n = s.nAirports;
        outgoing = new long[n][];
        pairs = new long[n*n][];
        int[] departures = new int[n], connections = new int[n*n];
        prices = new int[s.nFlights];
        arrivals = new int[s.nFlights];
        destinations = new int[s.nFlights];
        for (int id = 0; id < s.nFlights; id++) {
            departures[s.from(id)]++;
            connections[s.from(id)*n + s.to(id)]++;
        }
        for (int i=0; i<n; i++) outgoing[i] = new long[departures[i]];
        for (int i=0; i<pairs.length; i++) pairs[i] = new long[connections[i]];
        for (int id=0; id<s.nFlights; id++) {
            int from = s.from(id), to = s.to(id), pair = from*n + to;
            long entry = ((long)s.dep(id) << 32) | id;
            outgoing[from][--departures[from]] = entry;
            pairs[pair][--connections[pair]] = entry;
            prices[id] = s.price(id);
            arrivals[id] = s.arr(id);
            destinations[id] = to;
        }
        for (long[] flights : outgoing) Arrays.sort(flights);
        for (long[] flights : pairs) Arrays.sort(flights);
    }

    static int lower(long[] flights, int minute) {
        int pos = Arrays.binarySearch(flights, (long)minute << 32);
        return pos < 0 ? -pos-1 : pos;
    }

    record Route(int price, int duration, int a, int b, int c) {}
    static final Comparator<Route> ORDER = Comparator.comparingInt(Route::price)
            .thenComparingInt(Route::duration).thenComparingInt(Route::a)
            .thenComparingInt(Route::b).thenComparingInt(Route::c);

    static class Result {
        long count;
        TreeSet<Route> best = new TreeSet<>(ORDER);
        int cutoff = Integer.MAX_VALUE;
        void offer(Route route) {
            best.add(route);
            if (best.size()>10) best.pollLast();
            if (best.size()==10) cutoff = best.last().price;
        }
        void merge(Result other) {
            count += other.count;
            for (Route route : other.best) offer(route);
        }
    }

    void first(int a, int from, int target, Result r) {
        int via = destinations[a], start = s.dep(a);
        if (via == from) return;
        if (via == target) {
            r.count++;
            r.offer(new Route(prices[a], arrivals[a]-start, a,-1,-1));
            return;
        }
        long[] next = outgoing[via];
        int end = lower(next, arrivals[a]+361);
        for (int i=lower(next, arrivals[a]+60); i<end; i++) {
            int b = (int)next[i], stop = destinations[b];
            if (stop == from || stop == via) continue;
            int price = prices[a]+prices[b];
            if (stop == target) {
                r.count++;
                if (price <= r.cutoff) r.offer(new Route(price,arrivals[b]-start,a,b,-1));
                continue;
            }
            long[] last = pairs[stop*s.nAirports+target];
            int lo = lower(last, arrivals[b]+60), hi = lower(last, arrivals[b]+361);
            r.count += hi-lo;
            if (price > r.cutoff) continue;
            for (int j=lo; j<hi; j++) {
                int c = (int)last[j], total = price+prices[c];
                if (total <= r.cutoff) r.offer(new Route(total,arrivals[c]-start,a,b,c));
            }
        }
    }

    Result query(String[] q, String mode, int threads, int chunk, ExecutorService pool, long[] work) throws Exception {
        int from = s.airportId(q[0]), target = s.airportId(q[1]), day = Integer.parseInt(q[2]);
        long[] flights = outgoing[from];
        int lo = lower(flights,day*1440), hi = lower(flights,(day+1)*1440);
        Result result = new Result();
        if (mode.equals("seq")) {
            for (int i=lo; i<hi; i++) first((int)flights[i],from,target,result);
            work[0] = result.count;
            return result;
        }
        AtomicInteger cursor = new AtomicInteger(lo);
        List<Future<Result>> jobs = new ArrayList<>();
        for (int t=0; t<threads; t++) {
            int worker = t;
            FutureTask<Result> job = new FutureTask<>(() -> {
                Result local = new Result();
                if (mode.equals("static")) {
                    int begin = lo+(hi-lo)*worker/threads;
                    int end = lo+(hi-lo)*(worker+1)/threads;
                    for (int i=begin; i<end; i++) first((int)flights[i],from,target,local);
                } else {
                    for (int i=cursor.getAndAdd(chunk); i<hi; i=cursor.getAndAdd(chunk))
                        for (int j=i; j<Math.min(hi,i+chunk); j++) first((int)flights[j],from,target,local);
                }
                work[worker] = local.count;
                return local;
            });
            jobs.add(job);
            if (mode.equals("static")) new Thread(job).start();
            else pool.execute(job);
        }
        for (Future<Result> job : jobs) result.merge(job.get());
        return result;
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3) throw new IllegalArgumentException("Usage: RouteSearch seq|static|dynamic threads chunk [queryNumbers] [runs]");
        String mode = args[0];
        int threads = Integer.parseInt(args[1]), chunk = Integer.parseInt(args[2]);
        if (!Set.of("seq","static","dynamic").contains(mode) || threads<1 || chunk<1) throw new IllegalArgumentException("Invalid search options");
        RouteSearch engine = new RouteSearch(Schedule.open(Path.of("../data/schedule.bin")));
        List<String> queries = Files.readAllLines(Path.of("../data/queries.txt"));
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (int i=0; i<queries.size(); i++) {
                if (args.length>3 && !Arrays.asList(args[3].split(",")).contains(""+(i+1))) continue;
                String[] q = queries.get(i).split(" ");
                int runs = args.length>4 ? Integer.parseInt(args[4]) : 1;
                for (int run=0; run<runs; run++) {
                    long[] work = new long[threads];
                    long start = System.nanoTime();
                    Result r = engine.query(q,mode,threads,chunk,pool,work);
                    double ms = (System.nanoTime()-start)/1e6;
                    System.out.printf(Locale.ROOT,"Q%d %s count=%d ms=%.3f%n",i+1,queries.get(i),r.count,ms);
                    for (Route route : r.best)
                        System.out.printf("  %d %d %d%s%s%n",route.price,route.duration,route.a,
                                route.b<0 ? "" : "-"+route.b,route.c<0 ? "" : "-"+route.c);
                    if (run==runs-1) System.err.println("Q"+(i+1)+" routes per worker "+Arrays.toString(work));
                }
            }
        }
    }
}
