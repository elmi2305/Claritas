/*
 * Adapted from BTW-Community/Neodymium v0.4.1, commit
 * 600e29a4d1877bec9ca02e9e23970bac42b1fcfc.
 * Copyright (C) 2022 makamys and Neodymium contributors.
 * SPDX-License-Identifier: LGPL-3.0-only
 * Direct BTW base-source integration; see third_party/NEODYMIUM.md.
 */
package makamys.neodymium.util;


import java.util.Map;
import java.util.Set;
import java.util.Stack;

public class Preprocessor {
    
    public static String preprocess(String text, Map<String, String> defines) {
        String[] lines = text.replaceAll("\\r\\n", "\n").split("\\n");
        
        var ifElseBlockStatus = new Stack<IfElseBlockStatus>();
        ifElseBlockStatus.push(IfElseBlockStatus.NONE);
        var ifElseConditionMet = new Stack<Boolean>();
        
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            
            boolean commentLine = false;
            
            String preProcLine = line.trim();
            if(preProcLine.startsWith("#ifdef ")) {
                ifElseBlockStatus.push(IfElseBlockStatus.IF);
                boolean prev = ifElseConditionMet.isEmpty() || ifElseConditionMet.peek();
                ifElseConditionMet.push(prev && defines.containsKey(preProcLine.split(" ")[1]));
                commentLine = true;
            } else if(preProcLine.startsWith("#else")) {
                if (ifElseBlockStatus.peek() == IfElseBlockStatus.NONE) {
                    throw new IllegalStateException("#else encountered outside of an ifdef block!");
                }
                var curr = !ifElseConditionMet.pop();
                var prev = ifElseConditionMet.isEmpty() || ifElseConditionMet.peek();
                ifElseConditionMet.push(prev && curr);
                ifElseBlockStatus.pop();
                ifElseBlockStatus.push(IfElseBlockStatus.ELSE);
                commentLine = true;
            } else if(preProcLine.startsWith("#endif")) {
                if (ifElseBlockStatus.peek() == IfElseBlockStatus.NONE) {
                    throw new IllegalStateException("#endif encountered outside of an ifdef/else block!");
                }
                ifElseBlockStatus.pop();
                ifElseConditionMet.pop();
                commentLine = true;
            } else {
                if(ifElseBlockStatus.peek() == IfElseBlockStatus.IF && !ifElseConditionMet.peek()) {
                    commentLine = true;
                }
                if(ifElseBlockStatus.peek() == IfElseBlockStatus.ELSE && !ifElseConditionMet.peek()) {
                    commentLine = true;
                }
            }
            
            if (commentLine) {
                lines[i] = "//" + line;
            } else {
                for (Map.Entry<String, String> define : defines.entrySet()) {
                    line = line.replace(define.getKey(), define.getValue());
                }
                lines[i] = line;
            }
        }
        
        return String.join("\n", lines);
    }

    public static enum IfElseBlockStatus {
        NONE, IF, ELSE
    }
    
}
