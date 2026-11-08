/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.util;
import java.util.Arrays;
/** Small primitive bucket used instead of adding a Trove dependency to the base game. */
public final class IntBucket {
    private int[] values=new int[64]; private int size;
    public void add(int value) { if(size==values.length) values=Arrays.copyOf(values,size*2); values[size++]=value; }
    public int size() { return size; }
    public void resetQuick() { size=0; }
    public void toArray(int[] target,int source,int destination,int length) { System.arraycopy(values,source,target,destination,length); }
}
