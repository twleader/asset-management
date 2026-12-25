package com.steven.assets.service.srpp.report;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.steven.assets.repository.SrppReportRepository.ReservationRef;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.SourceIdentity;
import com.steven.assets.service.srpp.report.SrppReportReservationProjectionStore.StoredProjection;
import com.steven.assets.srpp.SrppJcs;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

/** Reuses projections of verified immutable packages, never a new financial authority. */
final class SrppReportReservationProjectionCache {
    static final int MAX_ENTRIES=262_144;
    static final int MAX_OWNER_ENTRIES=65_536;
    static final long MAX_WEIGHT=96L*1024*1024;
    static final long KEY_WEIGHT=512;
    private static final int PROJECTION_VERSION = 1;
    private static final int DURABLE_MAX_BYTES = 64 * 1024;
    private static final long DURABLE_RETRY_NANOS = Duration.ofMinutes(1).toNanos();
    record Key(long owner,UUID id,String metadataSha256) {}
    record Stats(long hits,long misses,long admissionRejected,int entries,long bytes,
                 long durableHits,long durableErrors,long bodyLoads) {}
    private record Entry(byte[] canonical,long weight) {}
    static final class Scan {
        private boolean durableFailed;
    }
    private final int maxEntries,maxOwnerEntries;
    private final long maxWeight;
    private final SrppReportReservationProjectionStore durable;
    private final Map<Key,Entry> entries=new HashMap<>();
    private final Map<Long,Integer> ownerEntries=new HashMap<>();
    private long weight,hits,misses,admissionRejected,durableHits,durableErrors,bodyLoads;
    private volatile long retryDurableAt = Long.MIN_VALUE;

    SrppReportReservationProjectionCache(){this(null,MAX_ENTRIES,MAX_OWNER_ENTRIES,MAX_WEIGHT);}
    SrppReportReservationProjectionCache(SrppReportReservationProjectionStore durable){
        this(durable,MAX_ENTRIES,MAX_OWNER_ENTRIES,MAX_WEIGHT);
    }
    SrppReportReservationProjectionCache(int maxEntries,int maxOwnerEntries,long maxWeight){
        this(null,maxEntries,maxOwnerEntries,maxWeight);
    }
    private SrppReportReservationProjectionCache(SrppReportReservationProjectionStore durable,
                                                 int maxEntries,int maxOwnerEntries,long maxWeight){
        this.durable=durable;
        if(maxEntries<1||maxOwnerEntries<1||maxOwnerEntries>maxEntries||maxWeight<KEY_WEIGHT)throw new IllegalArgumentException("INVALID_RESERVATION_CACHE_LIMITS");
        this.maxEntries=maxEntries;this.maxOwnerEntries=maxOwnerEntries;this.maxWeight=maxWeight;
    }
    static Key key(ReservationRef ref){return key(sourceIdentity(ref));}
    static Key key(SourceIdentity source){
        ObjectNode metadata=JsonNodeFactory.instance.objectNode();
        metadata.put("id",source.packageId().toString()).put("sharedId",source.sharedCalculationId().toString()).put("owner",source.owner())
                .put("date",source.date().toString()).put("slot",source.slot()).put("policy",source.policyHash()).put("swagger",source.swaggerHash()).put("calculator",source.calculatorVersion())
                .put("consumer",source.consumer()).put("stateHash",source.consumerStateHash()).put("inputHash",source.inputHash()).put("contentHash",source.contentHash())
                .put("status",source.status()).put("publishedAt",source.publishedAt().toString());
        return new Key(source.owner(),source.packageId(),SrppJcs.hash(metadata));
    }
    ObjectNode get(Key key,Supplier<ObjectNode> verifiedProjection){
        return getBytes(key, () -> canonicalBytes(verifiedProjection.get()));
    }
    ObjectNode get(ReservationRef ref,Scan scan,Supplier<ObjectNode> verifiedProjection){
        Key key=key(ref);
        return getBytes(key, () -> load(ref,key,scan,verifiedProjection));
    }
    private ObjectNode getBytes(Key key,Supplier<byte[]> verifiedProjection){
        byte[] hit;
        synchronized(this){Entry existing=entries.get(key);hit=existing==null?null:existing.canonical();if(hit==null)misses++;else hits++;}
        if(hit!=null)return decode(hit);
        // Validation and repository IO are outside the global lock; failed loaders cannot be admitted.
        byte[] canonical=verifiedProjection.get();
        long candidateWeight=KEY_WEIGHT+canonical.length;
        synchronized(this){
            Entry raced=entries.get(key);
            if(raced!=null)return decode(raced.canonical());
            int count=ownerEntries.getOrDefault(key.owner(),0);
            if(entries.size()>=maxEntries||count>=maxOwnerEntries||candidateWeight>maxWeight-weight)admissionRejected++;
            else{entries.put(key,new Entry(canonical,candidateWeight));ownerEntries.put(key.owner(),count+1);weight+=candidateWeight;}
        }
        return decode(canonical);
    }
    private byte[] load(ReservationRef ref,Key key,Scan scan,Supplier<ObjectNode> verifiedProjection){
        if(durableAvailable(scan)){
            try{
                var saved=durable.find(key.owner(),key.id(),key.metadataSha256(),PROJECTION_VERSION);
                if(saved.isPresent()){
                    byte[] canonical=validateStored(key,saved.get());
                    if(canonical!=null){
                        synchronized(this){durableHits++;}
                        return canonical;
                    }
                    synchronized(this){durableErrors++;}
                }
            }catch(SrppReportReservationProjectionStore.Unavailable failure){
                durableFailed(scan);
            }
        }

        synchronized(this){bodyLoads++;}
        ObjectNode projection=verifiedProjection.get();
        byte[] canonical=canonicalBytes(projection);
        if(durableAvailable(scan)&&canonical.length<=DURABLE_MAX_BYTES&&validProjection(projection)){
            String jcs=new String(canonical,StandardCharsets.UTF_8);
            try{
                durable.saveVerified(sourceIdentity(ref),key.metadataSha256(),PROJECTION_VERSION,
                        new StoredProjection(jcs,checksum(key,jcs)));
            }catch(SrppReportReservationProjectionStore.Unavailable failure){
                durableFailed(scan);
            }
        }
        return canonical;
    }
    static SourceIdentity sourceIdentity(ReservationRef ref){
        var scope=ref.scope();
        return new SourceIdentity(scope.owner(),ref.id(),ref.sharedId(),ref.consumer(),scope.date(),scope.slot(),
                scope.policy(),scope.swagger(),scope.calculator(),ref.stateHash(),ref.inputHash(),
                ref.contentHash(),ref.status(),ref.publishedAt());
    }
    private boolean durableAvailable(Scan scan){
        return durable!=null&&!scan.durableFailed&&System.nanoTime()>=retryDurableAt;
    }
    private synchronized void durableFailed(Scan scan){
        durableErrors++;
        scan.durableFailed=true;
        // One pool/SQL failure must not impose the same timeout on thousands of following refs.
        retryDurableAt=System.nanoTime()+DURABLE_RETRY_NANOS;
    }
    private static byte[] validateStored(Key key,StoredProjection saved){
        String raw=saved.canonical();
        if(raw==null||raw.length()>DURABLE_MAX_BYTES)return null;
        byte[] bytes=raw.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>DURABLE_MAX_BYTES||!checksum(key,raw).equals(saved.checksum()))return null;
        try{
            var projection=SrppJcs.parseStrict(raw);
            return projection instanceof ObjectNode object&&validProjection(object)
                    &&raw.equals(SrppJcs.canonicalize(object))?bytes:null;
        }catch(IllegalArgumentException invalid){
            return null;
        }
    }
    /** Retention may drop a report only when the same proof used for reads shows it reserves nothing. */
    static boolean verifiedWithoutReservations(SourceIdentity source,String metadataSha256,int version,StoredProjection saved){
        Key key=key(source);
        if(!key.metadataSha256().equals(metadataSha256)||version!=PROJECTION_VERSION)return false;
        byte[] canonical=validateStored(key,saved);
        return canonical!=null&&decode(canonical).path("reportRows").isEmpty();
    }
    private static boolean validProjection(ObjectNode summary){
        if(summary.size()!=2||!summary.path("bondCandidates").isArray()||!summary.path("reportRows").isArray())return false;
        for(var rows:summary)for(var row:rows)if(!row.isObject())return false;
        return true;
    }
    private static String checksum(Key key,String canonical){
        return SrppJcs.sha256Hex(key.owner()+"\n"+key.id()+"\n"+key.metadataSha256()+"\n"+PROJECTION_VERSION+"\n"+canonical);
    }
    private static byte[] canonicalBytes(ObjectNode projection){
        return SrppJcs.canonicalize(projection).getBytes(StandardCharsets.UTF_8);
    }
    /** Bounded initial candidates: the scan removes observed keys and never appends history. */
    synchronized Set<Key> ownerKeys(long owner){
        Set<Key> keys=new HashSet<>();for(Key key:entries.keySet())if(key.owner()==owner)keys.add(key);return keys;
    }
    /** Call only after the complete all-history traversal succeeded; new admissions are not candidates. */
    synchronized void pruneMissing(long owner,Set<Key> missing){
        for(Key key:missing)if(key.owner()==owner){
            Entry removed=entries.remove(key);
            if(removed!=null){weight-=removed.weight();ownerEntries.compute(owner,(ignored,count)->count==null||count<=1?null:count-1);}
        }
    }
    synchronized Stats stats(){return new Stats(hits,misses,admissionRejected,entries.size(),weight,durableHits,durableErrors,bodyLoads);}
    private static ObjectNode decode(byte[] bytes){return (ObjectNode)SrppJcs.parseStrict(new String(bytes,StandardCharsets.UTF_8));}
}
