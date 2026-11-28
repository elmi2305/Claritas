package makamys.neodymium.lod;

import java.util.ArrayList;
import java.util.List;

public final class BiomeScratch {

        private int intCacheSize = 256;

        /**
         * A list of pre-allocated int[256] arrays that are currently unused and can be returned by getIntCache()
         */
        private final List<int[]> freeSmallArrays = new ArrayList<>();

        /**
         * A list of pre-allocated int[256] arrays that were previously returned by getIntCache() and which will not be re-
         * used again until resetIntCache() is called.
         */
        private final List<int[]> inUseSmallArrays = new ArrayList<>();

        /**
         * A list of pre-allocated int[cacheSize] arrays that are currently unused and can be returned by getIntCache()
         */
        private final List<int[]> freeLargeArrays = new ArrayList<>();

        /**
         * A list of pre-allocated int[cacheSize] arrays that were previously returned by getIntCache() and which will not
         * be re-used again until resetIntCache() is called.
         */
        private final List<int[]> inUseLargeArrays = new ArrayList<>();

        public int[] getIntCache(int par0)
        {
            int[] var1;

            if (par0 <= 256)
            {
                if (freeSmallArrays.isEmpty())
                {
                    var1 = new int[256];
                    inUseSmallArrays.add(var1);
                    return var1;
                }
                else
                {
                    var1 = (int[])freeSmallArrays.remove(freeSmallArrays.size() - 1);
                    inUseSmallArrays.add(var1);
                    return var1;
                }
            }
            else if (par0 > intCacheSize)
            {
                intCacheSize = par0;
                freeLargeArrays.clear();
                inUseLargeArrays.clear();
                var1 = new int[intCacheSize];
                inUseLargeArrays.add(var1);
                return var1;
            }
            else if (freeLargeArrays.isEmpty())
            {
                var1 = new int[intCacheSize];
                inUseLargeArrays.add(var1);
                return var1;
            }
            else
            {
                var1 = (int[])freeLargeArrays.remove(freeLargeArrays.size() - 1);
                inUseLargeArrays.add(var1);
                return var1;
            }
        }

        /**
         * Mark all pre-allocated arrays as available for re-use by moving them to the appropriate free lists.
         */
        public void resetIntCache()
        {
            // Point sampling resets this cache twice per query. Discarding one
            // idle array each time forces it to be reallocated on the next query.
            // Indexed transfer also avoids ArrayList.addAll's temporary array.
            // Retention is bounded per thread, including ordinary world generation.
            for(int i=0;i<inUseLargeArrays.size()&&freeLargeArrays.size()<128;++i)
                freeLargeArrays.add(inUseLargeArrays.get(i));
            for(int i=0;i<inUseSmallArrays.size()&&freeSmallArrays.size()<256;++i)
                freeSmallArrays.add(inUseSmallArrays.get(i));
            inUseLargeArrays.clear();
            inUseSmallArrays.clear();
        }

        public String func_85144_b()
        {
            return "cache: " + freeLargeArrays.size() + ", tcache: " + freeSmallArrays.size() + ", allocated: " + inUseLargeArrays.size() + ", tallocated: " + inUseSmallArrays.size();
        }

    }
