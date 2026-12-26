package com.slz.crm.knowledge.retrieval;

import java.util.regex.Pattern;

/** 承重句判定：识别含数字、键值冒号、序号条目或条款引用的关键句子以在压缩时优先保留。 */
final class LoadBearingSentences {
  private static final Pattern NUMBERED_ITEM =
      Pattern.compile("^\\s*[（(]?[0-9一二三四五六七八九十]{1,4}[）)、，.．]");
  private static final Pattern CLAUSE_REF = Pattern.compile("第[0-9一二三四五六七八九十百]+[条款章项步期季度]{1,2}");

  private LoadBearingSentences() {}

  static boolean isLoadBearing(String sentence) {
    return containsDigit(sentence)
        || sentence.contains("：")
        || sentence.contains(": ")
        || NUMBERED_ITEM.matcher(sentence).find()
        || CLAUSE_REF.matcher(sentence).find();
  }

  private static boolean containsDigit(String sentence) {
    boolean found = false;
    for (int index = 0; index < sentence.length() && !found; index++) {
      found = Character.isDigit(sentence.charAt(index));
    }
    return found;
  }
}
