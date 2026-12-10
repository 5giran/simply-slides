package com.simplyslides.pdf;

/** PDF 작업의 상태. QUEUED → RENDERING → READY / FAILED. FAILED는 다시 요청하면 QUEUED로 돌아간다. */
public enum PdfStatus {

	QUEUED, RENDERING, READY, FAILED

}
