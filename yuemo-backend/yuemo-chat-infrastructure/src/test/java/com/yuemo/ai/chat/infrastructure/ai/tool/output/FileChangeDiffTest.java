package com.yuemo.ai.chat.infrastructure.ai.tool.output;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link FileChangeDiff#compute} 行级 diff 计算单元测试。
 * <p>
 * 覆盖：新建文件（全新增）、局部替换（单 hunk 内 del/add 对齐）、多处改动（多个 hunk）、无变化（空 hunks）、 行数统计、尾部换行不产生多余空行。作为
 * java-diff-utils 委托逻辑的自带验证。
 * </p>
 */
class FileChangeDiffTest {

	@Test
	@DisplayName("新建文件：status=added，全部行为新增，无删除")
	void computeForNewFile() {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.ADDED, null, "a\nb\nc");

		assertThat(diff.filePath()).isEqualTo("a.txt");
		assertThat(diff.status()).isEqualTo(FileChangeDiff.ADDED);
		assertThat(diff.additions()).isEqualTo(3);
		assertThat(diff.deletions()).isZero();
		assertThat(diff.hunks()).hasSize(1);
		List<FileChangeDiff.DiffLine> lines = diff.hunks().get(0).lines();
		assertThat(lines).hasSize(3);
		assertThat(lines).allMatch(l -> l.type().equals(FileChangeDiff.DiffLine.ADD));
	}

	@Test
	@DisplayName("局部替换：hunk 内 del+add 对齐，无 context 行，行号正确")
	void computeForPartialEdit() {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.MODIFIED, "old\nkeep\n", "new\nkeep\n");

		assertThat(diff.status()).isEqualTo(FileChangeDiff.MODIFIED);
		assertThat(diff.additions()).isEqualTo(1);
		assertThat(diff.deletions()).isEqualTo(1);
		assertThat(diff.hunks()).hasSize(1);
		assertThat(diff.hunks().get(0).oldStart()).isEqualTo(1);
		assertThat(diff.hunks().get(0).newStart()).isEqualTo(1);

		List<FileChangeDiff.DiffLine> lines = diff.hunks().get(0).lines();
		assertThat(lines).extracting(FileChangeDiff.DiffLine::type)
			.containsExactly(FileChangeDiff.DiffLine.DEL, FileChangeDiff.DiffLine.ADD);
		assertThat(lines.get(0).text()).isEqualTo("old");
		assertThat(lines.get(1).text()).isEqualTo("new");
	}

	@Test
	@DisplayName("多处改动：每个改动区独立成一个 hunk，行数统计正确")
	void computeForMultipleEdits() {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.MODIFIED, "a1\nkeep1\nb1\nkeep2\nc1\n",
				"a2\nkeep1\nb2\nkeep2\nc2\n");

		assertThat(diff.additions()).isEqualTo(3);
		assertThat(diff.deletions()).isEqualTo(3);
		assertThat(diff.hunks()).hasSize(3);
		assertThat(diff.hunks().get(0).oldStart()).isEqualTo(1);
		assertThat(diff.hunks().get(1).oldStart()).isEqualTo(3);
		assertThat(diff.hunks().get(2).oldStart()).isEqualTo(5);
	}

	@Test
	@DisplayName("无变化：新增/删除均为 0，hunks 为空列表")
	void computeForUnchanged() {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.MODIFIED, "a\nb", "a\nb");

		assertThat(diff.additions()).isZero();
		assertThat(diff.deletions()).isZero();
		assertThat(diff.hunks()).isEmpty();
	}

	@Test
	@DisplayName("尾部换行不产生多余空行差异")
	void trailingNewlineNotCounted() {
		FileChangeDiff diff = FileChangeDiff.compute("a.txt", FileChangeDiff.MODIFIED, "a\n", "a\n");

		assertThat(diff.additions()).isZero();
		assertThat(diff.deletions()).isZero();
		assertThat(diff.hunks()).isEmpty();
	}

}