package com.tt66yy.reader.ui.debug

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 统一悬浮底部弹窗容器（设置弹窗 + 浏览历史弹窗 + 楼主发帖弹窗共用）：
 * - 基于原生 ModalBottomSheet 保留顺手下滑关闭手势与阻尼；
 * - 外层透明无默认 dragHandle，内部使用四边 24.dp 圆角悬浮卡片，四周 12.dp 悬浮边距，
 *   配合 navigationBarsPadding() + imePadding() 贴合输入法顶部无透明缝隙；
 * - 继承固定最大高度限高快照与防触底弹跳 NestedScrollConnection。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingModalBottomSheet(
    onDismissRequest: () -> Unit,
    maxSheetHeightDp: Dp,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    overscrollBlocker: NestedScrollConnection? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        dragHandle = null,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 12.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
            ),
        ) {
            val containerModifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeightDp.coerceAtLeast(320.dp))
                .let { base ->
                    if (overscrollBlocker != null) base.nestedScroll(overscrollBlocker) else base
                }

            Column(modifier = containerModifier) {
                // 卡片内部顶端居中极简拖拽指示条
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)),
                    )
                }

                content()
            }
        }
    }
}
