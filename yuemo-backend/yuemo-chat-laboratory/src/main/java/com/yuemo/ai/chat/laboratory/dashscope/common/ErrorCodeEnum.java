/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.yuemo.ai.chat.laboratory.dashscope.common;

/**
 * DashScope 错误码枚举。
 *
 * @author nuocheng.lxm
 * @since 1.0.0-M2
 */
public enum ErrorCodeEnum {

	READER_APPLY_LEASE_ERROR("ApplyLeaseError", "ApplyLease Error,请检查参数"),

	READER_UPLOAD_OSS_ERROR("UploadOssError", "UploadOss Error,请检查参数"),

	READER_ADD_FILE_ERROR("AddFileError", "AddFile Error,请检查文件"),

	READER_PARSE_FILE_ERROR("ParseFileError", "ParseFile Error,请检查文件"),

	SPLIT_DOCUMENT_ERROR("SplitDocumentError", "SplitDocumentError,请检查参数"),

	CREATE_INDEX_ERROR("CreateIndexError", "CreateIndexError,请检查参数"),

	INDEX_ADD_DOCUMENT_ERROR("IndexAddDocumentError", "IndexAddDocumentError,请检查参数"),

	RETRIEVER_DOCUMENT_ERROR("RetrieverError", "RetrieverError,请检查参数");

	private final String code;

	private final String message;

	ErrorCodeEnum(String code, String message) {
		this.code = code;
		this.message = message;
	}

	public String getCode() {
		return code;
	}

	public String message() {
		return message;
	}

}