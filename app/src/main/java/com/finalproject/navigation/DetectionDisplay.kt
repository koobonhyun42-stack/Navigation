package com.finalproject.navigation

import java.util.Locale

/**
 * 화면 표시 전용 헬퍼.
 * 인식 결과(BoundingBox)를 상태 표시 영역·바운딩박스 라벨에 쓰일 값으로 변환한다.
 * TTS·진동 안내 로직(FeedbackManager)과는 독립적이며, 인식/거리 계산 결과를 변경하지 않는다.
 */
object DetectionDisplay {

    /** 모델 클래스명을 화면에 표시할 한글 이름으로 변환한다. 매핑이 없으면 원래 이름을 그대로 쓴다. */
    fun koreanName(clsName: String): String {
        val name = clsName.lowercase(Locale.ROOT).trim()
        return when {
            name.contains("braille") || name.contains("block") -> "점자블록"
            name.contains("person") -> "사람"
            name.contains("vehicle") || name.contains("car") -> "차량"
            name.contains("bike") || name.contains("bicycle") -> "자전거"
            name.contains("stair") -> "계단"
            name.contains("hazard") || name.contains("sign") -> "위험표지판"
            name.contains("crosswalk") -> "횡단보도"
            else -> clsName
        }
    }

    /** 클래스 인덱스 기준 라벨을 우선 사용하고, 없으면 박스에 저장된 클래스명을 사용한다. */
    fun displayName(box: BoundingBox, labels: Array<String>): String {
        val raw = if (box.cls in labels.indices) labels[box.cls] else box.clsName
        return koreanName(raw)
    }

    /** 추정 거리가 유효한 객체 중 가장 가까운 객체. 유효한 거리가 없으면 null. */
    fun nearest(boxes: List<BoundingBox>): BoundingBox? =
        boxes.filter { it.distanceMeter > 0f }.minByOrNull { it.distanceMeter }
}
