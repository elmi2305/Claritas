/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.renderer;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import makamys.neodymium.util.Util;

/** A generic mesh that can be sent to the GPU for rendering. */
public abstract class Mesh {
	
    /** Can be null, unless gpuStatus is SENT */
	public ByteBuffer buffer;
	public int polygonCount;
	public boolean visible;
	public GPUStatus gpuStatus = GPUStatus.UNSENT;
	public GPUMemoryManager attachedManager = null;
	public int iFirst = -1, iCount = -1;
	public long offset = -1;
	public int pass;
	int x, y, z;
	public PolygonNormal normal = PolygonNormal.NONE;
    public NeoRegion containingRegion;
	public int verticesPerPolygon = -1;
	public int drawMode = -1;
	/** Exact Q6 signed-short positions; other meshes retain their float layout. */
	public boolean shortPositions;
	
	public double distSq(double x2, double y2, double z2) {
	    return Util.distSq(x + 0.5, y + 0.5, z + 0.5, x2, y2, z2);
	}
	
	public int bufferSize() {
	    return buffer == null ? 0 : buffer.limit();
	}
	
	public long getEnd() {
	    return offset + bufferSize();
	}
	
	public void prepareBuffer() {}
	public void destroyBuffer() {}
	
	public static enum GPUStatus {
	    UNSENT, SENT, PENDING_DELETE
	}

    public int writeToIndexBuffer(IntBuffer piFirst, IntBuffer piCount, int cameraXDiv, int cameraYDiv, int cameraZDiv, int pass) {
        piFirst.put(iFirst);
        piCount.put(iCount);
        
        return 1;
    }
}
