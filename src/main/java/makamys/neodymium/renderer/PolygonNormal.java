/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.renderer;

import org.lwjgl.util.vector.Vector3f;

public enum PolygonNormal {
    NONE, POSITIVE_X, NEGATIVE_X, POSITIVE_Y, NEGATIVE_Y, POSITIVE_Z, NEGATIVE_Z;

    public static PolygonNormal fromVector(Vector3f normal) {
        if(normal.getX() == 0f) {
            if(normal.getY() == 0f) {
                if(normal.getZ() > 0) {
                    return POSITIVE_Z;
                } else if(normal.getZ() < 0) {
                    return NEGATIVE_Z;
                }
            } else if(normal.getZ() == 0f) {
                if(normal.getY() > 0) {
                    return POSITIVE_Y;
                } else if(normal.getY() < 0) {
                    return NEGATIVE_Y;
                }
            }
        } else if(normal.getY() == 0f) {
            if(normal.getZ() == 0f) {
                if(normal.getX() > 0) {
                    return POSITIVE_X;
                } else if(normal.getX() < 0) {
                    return NEGATIVE_X;
                }
            }
        }
        return NONE;
    }
}
