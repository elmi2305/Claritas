package makamys.neodymium.lod;

/** Bijective internal scrambling before Trove folds a packed coordinate to 32 bits. */
final class LodKeyHash {
    static long mix(long key){
        key^=key>>>33;key*=0xff51afd7ed558ccdL;
        key^=key>>>33;key*=0xc4ceb9fe1a85ec53L;
        return key^(key>>>33);
    }
    static long unmix(long key){
        key^=key>>>33;key*=0x9cb4b2f8129337dbL;
        key^=key>>>33;key*=0x4f74430c22a54005L;
        return key^(key>>>33);
    }
    private LodKeyHash(){}
}
