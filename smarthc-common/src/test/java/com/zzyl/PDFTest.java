package com.smarthc;

import com.smarthc.common.utils.PDFUtil;

import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;

public class PDFTest {
    public static void main(String[] args) throws FileNotFoundException {
        InputStream fis = new FileInputStream("D:\\ZZYL\\Course\\09. 智能评估-集成AI大模型\\资料\\体检报告样例\\体检报告-刘爱国-男-69岁.pdf");
        String content = PDFUtil.pdfToString(fis);
        System.out.println(content);
    }
}
