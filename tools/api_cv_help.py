"""Chinese descriptions for the public OpenCV bindings in modules/opencv-api.js."""
import re

# Both the top-level functions and their Mat wrappers may share operations.
_OPERATIONS = {
    "Mat.prototype.and": "逐位与，等价于 bitwiseAnd",
    "Mat.prototype.or": "逐位或，等价于 bitwiseOr",
    "Mat.prototype.xor": "逐位异或，等价于 bitwiseXor",
    "Mat.prototype.add": "两个矩阵逐元素相加",
    "Mat.prototype.sub": "从当前矩阵逐元素减去另一矩阵",
    "Mat.prototype.absdiff": "计算对应元素之差的绝对值",
    "Mat.prototype.pyrUp": "上采样并用高斯滤波平滑，默认宽高加倍",
    "Mat.prototype.pyrDown": "高斯平滑后下采样，默认宽高约减半",
    "Mat.prototype.warpAffine": "使用 2×3 仿射矩阵进行几何变换",
    "Mat.prototype.warpPerspective": "使用 3×3 单应矩阵进行透视变换",
    "Mat.prototype.dct": "计算离散余弦变换",
    "Mat.prototype.idct": "计算离散余弦逆变换",
    "Mat.prototype.dft": "计算离散傅里叶变换",
    "Mat.prototype.idft": "计算离散傅里叶逆变换",
    "Mat": "保存图像像素或数值矩阵。循环处理大图时及时调用 release 释放不再使用的矩阵",
    "release": "释放当前矩阵的原生资源，释放后不要继续读写它",
    "at": "按行、列读取元素，多通道像素以向量表示",
    "atRaw": "按行、列读取原始元素，多通道像素保留为数组",
    "getData": "导出矩阵的原始字节，适合二进制处理",
    "getDataAsArray": "将矩阵内容展开为按行组织的数组，大图会产生较多对象",
    "getRegion": "提取矩形兴趣区域，适合缩小后续处理范围",
    "set": "写入指定位置的矩阵元素",
    "setTo": "用指定值填充矩阵或掩膜选中的区域",
    "copy": "复制矩阵数据",
    "copyTo": "将当前矩阵的数据复制到目标矩阵",
    "copyMakeBorder": "按边界规则在图像四周补充像素",
    "abs": "对元素取绝对值",
    "mul": "将矩阵元素乘以标量",
    "div": "将矩阵元素除以标量",
    "accumulate": "将输入逐元素累加到目标矩阵",
    "accumulateProduct": "累加两幅图像对应元素的乘积",
    "accumulateSquare": "累加各元素的平方",
    "accumulateWeighted": "按权重更新累积图像，可用于估计静态背景",
    "addWeighted": "对两幅图像加权求和，可用于混合图层",
    "adaptiveThreshold": "按邻域计算局部阈值，适合光照不均的图像",
    "applyColorMap": "用伪彩色色表显示图像中的强度差异",
    "bgrToGray": "将 BGR 图像转换成单通道灰度图",
    "bilateralFilter": "结合像素距离和颜色差异平滑图像，尽量保留边缘",
    "bitwiseAnd": "对相应元素逐位与，常用于掩膜求交",
    "bitwiseNot": "逐位取反，可反转二值掩膜",
    "bitwiseOr": "对相应元素逐位或，常用于合并掩膜",
    "bitwiseXor": "对相应元素逐位异或，可提取两个掩膜的差异",
    "blur": "用邻域平均值平滑图像",
    "canny": "用 Canny 算法提取边缘",
    "convertScaleAbs": "对元素缩放、加偏移、取绝对值并转为 8 位无符号数",
    "convertTo": "转换矩阵数值类型，可同时调整比例和偏移",
    "countNonZero": "统计单通道矩阵中非零元素的数量",
    "cvtColor": "转换颜色空间，转换码应与输入的实际通道顺序一致",
    "dilate": "膨胀亮区，可连接相邻的前景块",
    "drawArrowedLine": "在图像上绘制带箭头的线段",
    "drawCircle": "在图像上绘制圆",
    "drawContours": "在图像上标出轮廓",
    "drawLine": "在图像上绘制线段",
    "drawRectangle": "在图像上绘制矩形框",
    "drawDetection": "在图像上标注检测框及说明",
    "drawKeyPoints": "在图像上标出检测到的关键点",
    "drawMatches": "绘制两幅图像间的特征匹配连线",
    "drawTextBox": "在图像上绘制带背景的文字框",
    "eigen": "计算实对称矩阵的特征值和特征向量",
    "equalizeHist": "对灰度图做直方图均衡，改善全局对比度",
    "erode": "腐蚀亮区，可去除小块前景噪声",
    "fastNlMeansDenoisingColored": "用非局部均值方法对彩色图像去噪",
    "findContours": "从二值图中提取轮廓，检索模式决定是否保留层级",
    "findNonZero": "查找非零元素的坐标",
    "flip": "沿指定方向翻转图像",
    "gaussianBlur": "用高斯核平滑图像，可在边缘检测前抑制噪声",
    "getStructuringElement": "生成腐蚀、膨胀等形态学操作使用的结构元素",
    "getTextSize": "测量文字绘制尺寸，便于定位文字和背景框",
    "inRange": "生成范围掩膜，所有通道都落在上下限内的像素才会入选",
    "inpaint": "根据周围像素修复掩膜标出的图像区域",
    "laplacian": "计算拉普拉斯二阶导数，突出强度突变",
    "matchTemplate": "在图像中滑动模板并生成得分图。平方差法取最小值，相关法取最大值",
    "mean": "计算各通道平均值",
    "meanStdDev": "计算各通道均值和标准差",
    "medianBlur": "用邻域中值滤波，适合去除椒盐噪声",
    "minMaxLoc": "查找最小值、最大值及对应位置，常用于读取模板匹配得分图",
    "moments": "计算图像或轮廓的矩，可用于估计质心",
    "Moments": "保存图像矩和形状统计量",
    "huMoments": "从图像矩计算 Hu 不变矩，便于比较形状",
    "morphologyEx": "执行开运算、闭运算等形态学处理",
    "mulSpectrums": "将两个频谱逐元素相乘",
    "norm": "计算矩阵范数或矩阵间差异的大小",
    "normalize": "根据指定范数或数值区间归一化矩阵",
    "perspectiveTransform": "对点坐标做透视变换，不直接重采样整幅图像",
    "putText": "在图像上绘制文字",
    "reduce": "沿一个维度聚合矩阵，得到行或列统计量",
    "rescale": "按比例调整尺寸",
    "resize": "将图像缩放到指定尺寸",
    "resizeToMax": "保持宽高比，按最长边调整图像尺寸",
    "rotate": "按旋转标志将图像旋转 90 度或 180 度",
    "scharr": "用 Scharr 算子计算图像的一阶导数",
    "seamlessClone": "融合掩膜内的源图像与目标背景，减轻边界接缝",
    "sobel": "用 Sobel 算子计算指定方向的图像导数",
    "split": "把多通道矩阵拆成单通道矩阵",
    "splitChannels": "按通道拆分矩阵",
    "sum": "对各通道分别求和",
    "threshold": "按阈值处理像素，常用于分离前景与背景",
    "transform": "对每个元素的通道向量应用线性或仿射变换",
    "transpose": "交换矩阵的行和列",
    "and": "计算两个矩形的交集",
    "or": "计算能够包含两个矩形的最小轴对齐矩形",
    "pad": "调整矩形四周的边距",
    "toSquare": "将矩形调整为正方形",
    "boundingRect": "求旋转矩形的轴对齐外接矩形",
    "Rect": "描述轴对齐的矩形区域",
    "RotatedRect": "描述带旋转角度的矩形区域",
    "Size": "表示宽度和高度",
    "Contour": "表示轮廓及其点集",
    "imread": "从文件读取并解码图像",
    "imwrite": "将图像编码并写入文件，输出格式由文件扩展名决定",
    "imencode": "将图像编码为指定格式的字节数据",
    "imdecode": "从已编码的字节数据解码出图像",
    "imshow": "在命名预览窗口中显示矩阵图像",
    "imshowWait": "在命名窗口中显示图像并等待",
    "moveWindow": "调整指定预览窗口的位置",
    "destroyWindow": "按名称关闭一个预览窗口",
    "destroyAllWindows": "关闭当前会话创建的全部 OpenCV 预览窗口",
    "waitKey": "读取窗口按键码的低 8 位，未收到按键时返回 -1",
    "waitKeyEx": "读取窗口完整按键码，未收到按键时返回 -1",
    "VideoCapture": "打开视频输入，结束读取后调用 release",
    "VideoWriter": "将连续帧写入视频，结束后调用 release",
    "version": "查看当前 OpenCV 接口标注的主、次版本号",
    "xmodules": "查看扩展模块的启用标志",
    "getBuildInformation": "读取 OpenCV 构建选项，便于排查模块和后端差异",
    "setNumThreads": "设置 OpenCV 运算线程数",
    "getNumThreads": "查询 OpenCV 的运算线程配置",
    "getThreadNum": "查询 OpenCV 当前线程编号",
    "getMemMetrics": "查看分配总量、脚本已知用量及分配和释放次数",
    "isCustomMatAllocatorEnabled": "检查自定义矩阵分配器是否启用",
    "dangerousEnableCustomMatAllocator": "启用自定义矩阵分配器，用于内存诊断",
    "dangerousDisableCustomMatAllocator": "停用自定义矩阵分配器，尝试恢复原设置",
    "BFMatcher": "逐对比较描述子并寻找最近邻匹配",
    "match": "为查询描述子寻找最佳匹配",
    "knnMatch": "为每个查询描述子寻找多个最近邻，便于比较匹配距离",
    "BackgroundSubtractorKNN": "用近邻模型从连续帧中分离前景和背景",
    "BackgroundSubtractorMOG2": "用自适应混合高斯模型从连续帧中分离前景",
    "CascadeClassifier": "使用级联分类模型进行目标检测",
    "DescriptorMatch": "描述一对被匹配的特征及其距离",
    "DetectionROI": "描述目标检测的候选区域",
    "FeatureDetector": "特征点检测与描述接口",
    "KeyPoint": "表示特征点的位置、尺度等信息",
    "KeyPointDetector": "特征点检测接口",
    "HOGDescriptor": "计算方向梯度直方图特征，可用于滑窗检测",
    "detect": "在图像中定位特征点",
    "detectRegions": "提取最大稳定极值区域",
    "compute": "为关键点计算特征描述子",
    "goodFeaturesToTrack": "检测适合后续跟踪的角点",
    "SimpleBlobDetectorParams": "配置斑点检测的筛选条件",
    "HistAxes": "描述直方图的通道、区间和分箱设置",
    "calcHist": "统计指定通道的直方图",
    "plot1DHist": "将一维直方图绘制成图像",
    "FaceRecognizer": "人脸识别模型接口",
    "MultiTracker": "管理多个目标的跟踪器",
    "init": "使用初始帧和目标区域初始化跟踪器",
    "update": "根据新帧更新目标位置",
    "clear": "清除跟踪器状态",
    "NMSBoxes": "用非极大值抑制筛除重叠的候选检测框",
    "Net": "表示用于神经网络推理的网络对象",
    "setInput": "设置网络推理的输入张量",
    "forward": "执行神经网络前向推理",
    "blobFromImage": "将一幅图像预处理为神经网络输入张量",
    "blobFromImages": "将多幅图像预处理成批量输入张量",
    "readNet": "加载神经网络模型",
    "readNetFromCaffe": "加载 Caffe 网络",
    "readNetFromTensorflow": "加载 TensorFlow 网络",
    "OCRHMMClassifier": "表示隐马尔可夫文字解码器所用的字符分类器",
    "OCRHMMDecoder": "通过隐马尔可夫模型对字符序列进行解码",
    "createOCRHMMTransitionsTable": "构建字符序列的状态转移表",
    "SVM": "支持向量机模型，可用于分类或回归",
    "ParamGrid": "描述模型参数的搜索范围",
    "TrainData": "组织机器学习样本、标签和变量类型",
    "ml": "机器学习样本布局、变量类型与模型常量",
    "statModel": "统计模型的训练与预测标志",
    "termCriteria": "迭代终止条件类型，包括次数和误差限制",
    "TermCriteria": "组合迭代次数和精度要求，描述算法何时停止",
    "calibrateCamera": "根据物体点和图像点估计相机内参及畸变等参数",
    "calibrateCameraExtended": "执行相机标定并提供扩展误差统计",
    "cartToPolar": "将直角坐标转换为幅值和角度",
    "polarToCart": "将幅值和角度转换为直角坐标",
    "composeRT": "组合两次旋转和平移变换",
    "computeCorrespondEpilines": "计算一幅图像中的点在另一幅图像上对应的极线",
    "estimateAffine2D": "从二维对应点估计仿射变换",
    "estimateAffine3D": "从三维对应点估计仿射变换",
    "estimateAffinePartial2D": "估计包含平移、旋转和等比缩放的二维变换",
    "findEssentialMat": "根据两幅图像的对应点估计本质矩阵",
    "findFundamentalMat": "根据两幅图像的对应点估计基础矩阵",
    "findHomography": "估计两个平面间的单应矩阵，可用于图像对齐",
    "fitLine": "为点集拟合直线",
    "getAffineTransform": "根据三对对应点计算二维仿射矩阵",
    "getPerspectiveTransform": "根据四对对应点计算透视变换矩阵",
    "getRotationMatrix2D": "根据中心点、角度和缩放比例构造二维旋转矩阵",
    "getValidDisparityROI": "计算双目匹配中视差有效的矩形区域",
    "initCameraMatrix2D": "估计相机标定所需的初始内参矩阵",
    "kmeans": "将样本按距离聚为指定数量的簇",
    "partition": "按自定义等价关系对元素分组",
    "projectPoints": "根据相机参数将三维点投影到图像平面",
    "recoverPose": "根据本质矩阵和匹配点恢复相机相对姿态",
    "sampsonDistance": "用 Sampson 距离衡量点对的极几何误差",
    "solve": "求解线性方程组",
    "solveP3P": "根据三维点与图像点的对应关系求相机姿态候选解",
    "solvePnP": "根据三维点、图像点和相机参数估计姿态",
    "solvePnPRansac": "用 RANSAC 排除异常对应点后估计相机姿态",
    "stereoCalibrate": "估计双目相机的标定参数与相对位置",
    "stereoRectifyUncalibrated": "从基础矩阵和匹配点计算未标定双目的校正变换",
    "undistortPoints": "校正相机镜头畸变导致的点坐标偏差",
}

_CONSTANTS = {
    "ADAPTIVE_THRESH_GAUSSIAN_C": "用局部高斯加权平均值减去偏移量作阈值",
    "ADAPTIVE_THRESH_MEAN_C": "用局部均值减去偏移量作阈值",
    "IMREAD_UNCHANGED": "按原有深度和通道读取，保留图像自带的透明通道",
    "IMREAD_GRAYSCALE": "按单通道灰度读取图像",
    "IMREAD_COLOR": "按三通道 BGR 彩色图读取",
    "IMREAD_COLOR_BGR": "按 BGR 通道顺序读取彩色图",
    "IMREAD_COLOR_RGB": "按 RGB 通道顺序读取彩色图",
    "IMREAD_IGNORE_ORIENTATION": "读取图像时忽略 EXIF 方向标记",
    "IMREAD_ANYDEPTH": "在格式支持时保留原有高位深",
    "IMREAD_ANYCOLOR": "允许解码器按源文件选择颜色格式",
    "IMREAD_LOAD_GDAL": "指定 GDAL 读取后端，实际支持取决于构建",
    "IMWRITE_JPEG_QUALITY": "设置 JPEG 编码质量，在清晰度和文件体积之间取舍",
    "IMWRITE_PNG_COMPRESSION": "设置 PNG 压缩级别，级别越高通常编码越慢",
    "TM_SQDIFF": "模板匹配的平方差得分，越小越相似",
    "TM_SQDIFF_NORMED": "模板匹配的归一化平方差，越小越相似",
    "TM_CCORR": "用互相关评估模板匹配，取最大值",
    "TM_CCORR_NORMED": "用归一化互相关评估模板匹配，取最大值",
    "TM_CCOEFF": "减去局部均值后计算模板相关性，取最大值",
    "TM_CCOEFF_NORMED": "模板匹配的归一化相关系数，越大越相似",
    "THRESH_BINARY": "高于阈值的像素设为最大值，其余置零",
    "THRESH_BINARY_INV": "高于阈值的像素置零，其余设为最大值",
    "THRESH_OTSU": "用大津法自动选取全局阈值",
    "THRESH_TRIANGLE": "用三角法从直方图估计阈值",
    "THRESH_TRUNC": "高于阈值的像素截断为阈值",
    "THRESH_TOZERO": "不高于阈值的像素置零，其余保留",
    "THRESH_TOZERO_INV": "高于阈值的像素置零，其余保留",
    "THRESH_DRYRUN": "只计算阈值，不写入结果图像",
    "THRESH_MASK": "提取阈值处理类型的位掩码",
    "RETR_EXTERNAL": "只检索最外层轮廓",
    "RETR_LIST": "检索所有轮廓，不保留父子层级",
    "RETR_TREE": "检索轮廓并保留完整嵌套关系",
    "RETR_CCOMP": "按外轮廓与孔洞组织两级层次",
    "CHAIN_APPROX_SIMPLE": "压缩连续直线段，仅保留端点",
    "CHAIN_APPROX_NONE": "保留轮廓上的全部相邻点",
    "MORPH_OPEN": "先腐蚀再膨胀，去除小亮点",
    "MORPH_CLOSE": "先膨胀再腐蚀，填补小暗洞",
    "MORPH_TOPHAT": "原图减去开运算结果，突出细小亮区",
    "MORPH_BLACKHAT": "闭运算结果减去原图，突出细小暗区",
    "MORPH_GRADIENT": "用膨胀和腐蚀结果之差突出边界",
    "INTER_AREA": "按像素区域关系重采样，常用于缩小图像",
    "INTER_LINEAR": "双线性插值，兼顾速度与平滑度",
    "INTER_NEAREST": "最近邻插值，缩放标签或掩膜时避免引入新类别",
    "INTER_CUBIC": "双三次插值，适用于需要较平滑边缘的缩放",
    "INTER_LANCZOS4": "使用 Lanczos 插值重采样",
    "COLOR_COLORCVT_MAX": "颜色转换代码的范围上界",
    "REGULAR": "兼容常量，当前脚本绑定将其值设为 1",
    "CAP_ANY": "由 OpenCV 自动选择视频采集后端",
    "CAP_PROP_FRAME_WIDTH": "视频帧宽度，单位为像素",
    "CAP_PROP_FRAME_HEIGHT": "视频帧高度，单位为像素",
    "CAP_PROP_FPS": "视频标称帧率，单位为帧每秒",
    "CAP_PROP_FRAME_COUNT": "视频文件的总帧数",
    "CAP_PROP_POS_MSEC": "视频当前播放位置，单位为毫秒",
    "CAP_PROP_POS_FRAMES": "下一帧从零开始的索引",
    "CAP_PROP_FOURCC": "视频编解码器的四字符代码",
    "CAP_PROP_AUTOFOCUS": "自动对焦选项，取决于摄像头和采集后端",
    "BORDER_CONSTANT": "用固定值填充图像边界",
    "BORDER_REPLICATE": "用最近的边缘像素向外填充",
    "BORDER_REFLECT": "镜像填充边界，重复边缘像素",
    "BORDER_REFLECT_101": "镜像填充边界，跳过最外侧像素",
    "BORDER_REFLECT101": "镜像填充边界，跳过最外侧像素",
    "BORDER_WRAP": "用图像另一侧的像素循环填充边界",
    "NORM_HAMMING": "按不同位的数量计算二进制描述子之间的距离",
    "NORM_L1": "按元素绝对值之和计算范数",
    "NORM_L2": "按平方和的平方根计算范数",
    "NORM_L2SQR": "计算 L2 范数的平方",
    "NORM_MINMAX": "按最小值和最大值将数据映射到指定区间",
    "SOLVEPNP_DLS": "兼容旧版的 DLS 标志，本实现映射到 EPNP",
    "SOLVEPNP_UPNP": "兼容旧版的 UPNP 标志，本实现映射到 EPNP",
    "SOLVEPNP_MAX_COUNT": "姿态求解方法的枚举上界",
    "FILLED": "绘图时填充图形内部",
    "RANSAC": "用随机采样一致性方法抑制离群点",
    "LMEDS": "用最小中值方法稳健估计模型",
    "RHO": "单应矩阵估计中的 RHO 稳健算法",
    "NORMAL_CLONE": "无缝克隆时采用普通融合",
    "MIXED_CLONE": "无缝克隆时混合源图和目标图的梯度",
    "MONOCHROME_TRANSFER": "无缝克隆中的单色迁移模式",
    "SLIC": "标准 SLIC 超像素分割模式",
    "SLICO": "自动调整紧致度的 SLIC 超像素模式",
    "MSLIC": "基于流形的 SLIC 超像素模式",
    "ROTATE_90_CLOCKWISE": "顺时针旋转 90 度",
    "ROTATE_90_COUNTERCLOCKWISE": "逆时针旋转 90 度",
    "ROTATE_180": "旋转 180 度",
}

_FAMILIES = {
    "CAP_PROP_": "视频采集属性", "CAP_MODE_": "视频采集的输出格式", "CAP_": "视频采集后端标识",
    "VIDEOWRITER_PROP_": "视频写入属性", "CC_STAT_": "连通区域统计字段",
    "CALIB_FIX_": "标定时固定的参数", "CALIB_": "相机标定标志", "SOLVEPNP_": "相机姿态求解方法",
    "BORDER_": "图像边界处理模式", "CHAIN_APPROX_": "轮廓点近似算法", "COLORMAP_": "伪彩色色表",
    "CV_CONTOURS_MATCH_": "轮廓形状匹配方式", "DCT_": "离散余弦变换标志", "DFT_": "离散傅里叶变换标志",
    "DIST_LABEL_": "距离变换的标签类型", "DIST_MASK_": "距离变换的掩膜规格", "DIST_": "距离函数",
    "FLOODFILL_": "漫水填充标志", "FM_": "基础矩阵估计方法", "FONT_": "文字绘制的字体或字形标志",
    "GC_": "GrabCut 前景分割标志", "HISTCMP_": "直方图比较方法", "HOUGH_": "霍夫变换方法",
    "IMWRITE_": "图像编码选项", "INPAINT_": "图像修复方法", "INTER_": "插值相关常量",
    "KMEANS_": "聚类初始中心或标签选项", "LINE_": "绘图线型", "MORPH_": "形态学操作或结构元素",
    "NORM_": "范数计算或归一化标志", "OCR_": "文字识别选项", "RETR_": "轮廓检索模式",
    "WARP_": "图像几何变换标志",
}


def _meaning(key):
    if key in _CONSTANTS:
        return _CONSTANTS[key]
    if key in _OPERATIONS:
        return _OPERATIONS[key]
    if ".prototype." in key:
        return _OPERATIONS.get(key.rsplit(".", 1)[-1], "")
    match = re.fullmatch(r"COLOR_(\w+?)2([A-Za-z]\w*?)(?:_([A-Z0-9]+))?", key)
    if match:
        source, target, layout = match.groups()
        note = ""
        if layout in ("VNG", "EA"):
            note = "，采用 VNG 插值" if layout == "VNG" else "，采用边缘感知插值"
        elif layout == "FULL":
            note = "，采用完整色相范围"
        elif layout and source == "YUV":
            source += "（" + layout + "）"
        elif layout:
            target += "（" + layout + "）"
        return f"颜色转换码，将 {source} 转为 {target}{note}"
    match = re.fullmatch(r"CV_(\d+)([USF])(?:C([1-4]))?", key)
    if match:
        t = {"U": "无符号整数", "S": "有符号整数", "F": "浮点数"}[match[2]]
        channels = f"{match[3]} 通道矩阵，" if match[3] else "矩阵深度，"
        return f"{channels}每通道使用 {match[1]} 位{t}"
    match = re.fullmatch(r"IMREAD_REDUCED_(COLOR|GRAYSCALE)_(2|4|8)", key)
    if match:
        color = "彩色" if match[1] == "COLOR" else "灰度"
        return f"按原图宽高的 1/{match[2]} 读取{color}图像"
    if key.startswith(("HAAR_", "LBP_")):
        prefix, model = key.split("_", 1)
        return f"{prefix} 级联检测模型 {model} 的文件路径"
    if key.startswith("match"):
        method = key[8:] if key.startswith("matchKnn") else key[5:]
        if method.startswith(("BruteForce", "FlannBased")):
            target = "多个近邻" if key.startswith("matchKnn") else "最佳匹配"
            return f"按 {method} 方式匹配特征描述子，为每个查询查找{target}"
    if key.endswith("Detector"):
        return f"使用 {key[:-8]} 算法检测图像特征点"
    if key.endswith("FaceRecognizer"):
        return f"使用 {key[:-14]} 方法识别人脸"
    if key.startswith("Superpixel"):
        return f"按 {key[10:]} 算法将图像分成超像素区域"
    if key.startswith("Tracker"):
        if key.endswith("Params"):
            return f"配置 {key[7:-6]} 目标跟踪器的参数"
        return f"通过 {key[7:]} 算法在连续帧中跟踪目标"
    if key.startswith("loadOCRHMMClassifier"):
        return f"加载文字解码所用的 {key[20:]} 字符分类模型"
    if re.fullmatch(r"(Vec|Point)\d?", key):
        dims = key[-1] + " 维" if key[-1].isdigit() else ""
        return "表示" + dims + ("向量" if key.startswith("Vec") else "点坐标")
    for prefix, family in _FAMILIES.items():
        if key.startswith(prefix):
            return f"{family}（{key[len(prefix):]}）"
    return ""


def describe(name: str) -> str:
    """Describe one indexed cv member. Leave other modules alone."""
    if not name.startswith("opencv."):
        return ""
    key = name[7:]
    deferred = key.endswith("Async")
    text = _meaning(key[:-5] if deferred else key)
    if not text:
        return ""
    # opencv-api.js wraps these methods in Promise.resolve().then(...).
    return text + ("。返回 Promise，由同一引擎线程调度。" if deferred else "。")
