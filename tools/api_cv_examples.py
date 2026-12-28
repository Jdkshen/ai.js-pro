"""Public OpenCV parameter and result contracts from the bundled opencv-api.js.

Each fixture is a small executable expression, shared with the Android smoke
tests. Convert those inputs to example calls without losing resource cleanup.
No filesystem, device, network or OpenCV access occurs during generation.
"""
from functools import lru_cache
import json
from pathlib import Path
import re


@lru_cache(maxsize=1)
def _fixtures():
    return json.loads(Path(__file__).with_name('api_cv_cases.json').read_text(encoding='utf8'))


def _expand(groups):
    return {name: val for names, val in groups.items() for name in names.split()}


_NONE = '无参数'
_MAT = 'Mat，用完调用 release()'
_VOID = 'undefined'
_PT = 'a:Point2[], b:Point2[]'
_MASK = 'mask?:Mat 单通道掩膜'
_BINARY = 'other:Mat，与原矩阵尺寸及类型一致'
_DRAW = 'color:数值或数组, thickness=1, lineType=8, shift=0'
_AXIS = 'depth:int, dx:int, dy:int'
_FEATURES = 'src:Mat, dst:Mat 浮点累加器'
_OBJ = 'objects:三维点[], pixels:二维点[], camera:3×3 Mat, dist?:畸变系数'
_STEREO = 'objects:三维点组, images:二维点组, size:Size'
_CALIBRATE = _STEREO + ', camera:Mat, dist?:畸变系数, flags=0, criteria?:TermCriteria'
_FILEREAD = 'path:string 可读的本地文件路径'
_ALIGN = ', method=RANSAC, error=3, maxIters=2000, confidence=0.99, refine=10'
_OCR = 'classifier:已加载的 OCRHMMClassifier, vocabulary:字符表, transitions:Mat, emissions:Mat, mode=0'
_BLOB = ', factor=1, size?:Size, mean=[0,0,0], swapRB=false, crop=false, depth=CV_32F'
_PARAMS = {
    'KCF': 'sigma,lambda,interp_factor,output_sigma_factor,pca_learning_rate,resize,split_coeff,wrap_kernel,compress_feature,max_patch_size,compressed_size,desc_pca,desc_npca,detect_thresh',
    'Boosting': 'numClassifiers,samplerOverlap,samplerSearchFactor,iterationInit,featureSetNumFeatures',
    'MIL': 'samplerInitInRadius,samplerSearchWinSize,samplerTrackInRadius,samplerInitMaxNegNum,samplerTrackMaxPosNum,samplerTrackMaxNegNum,featureSetNumFeatures',
}

# Parameter list on a Mat instance. Static wrappers receive the source as argument 1.
_MATRIX = _expand({
    'release getData getDataAsArray abs bitwiseNot transpose equalizeHist bgrToGray countNonZero sum split splitChannels findNonZero eigen': _NONE,
    'at atRaw': 'y:行号, x:列号，从 0 开始。也可传索引数组',
    'set': 'y:行号, x:列号, v:数值或长度等于通道数的数组',
    'getRegion': 'region:Rect，须在矩阵范围内',
    'setTo': 'value:数值或向量, ' + _MASK,
    'copy mean minMaxLoc meanStdDev': _MASK,
    'copyTo': 'dst:Mat, ' + _MASK,
    'cvtColor': 'code:COLOR_* 转换码, channels=0',
    'convertTo': 'type:CV_* 目标类型, alpha=1, beta=0',
    'convertScaleAbs': 'alpha=1, beta=0',
    'resize': 'rows:高, cols:宽, fx=0, fy=0, interpolation=INTER_LINEAR。也可用 Size 代替前两项',
    'rescale': 'scale:正数缩放倍数',
    'resizeToMax': 'maxSize:目标长边像素数',
    'threshold': 'threshold:number, max:number, type:THRESH_*',
    'adaptiveThreshold': 'max:number, method:ADAPTIVE_THRESH_*, type:THRESH_*, blockSize:大于 1 的奇数, c:number',
    'inRange': 'lo, hi 为下、上界数值或通道数组',
    'blur': 'size:Size, anchor?:Point2, border=BORDER_DEFAULT',
    'gaussianBlur': 'size:Size, sigmaX:number, sigmaY=0, border=BORDER_DEFAULT',
    'medianBlur': 'size:大于 1 的奇数核边长',
    'bilateralFilter': 'diameter:int, sigmaColor:number, sigmaSpace:number, border=BORDER_DEFAULT',
    'morphologyEx': 'kernel:Mat, op:MORPH_*, anchor?:Point2, iterations=1, border=0',
    'erode dilate': 'kernel:Mat, anchor?:Point2, iterations=1, border=0',
    'sobel': _AXIS + ', ksize=3, scale=1, delta=0, border=4',
    'scharr': _AXIS + ', scale=1, delta=0, border=4',
    'laplacian': 'depth:int, ksize=1, scale=1, delta=0, border=4',
    'canny': 'low:number, high:number, aperture=3, l2=false',
    'matchTemplate': 'template:Mat, method:TM_*, ' + _MASK,
    'flip': 'code:int，0 上下翻转，正数左右翻转，负数同时翻转',
    'rotate': 'code:ROTATE_* 旋转码',
    'copyMakeBorder': 'top:int, bottom:int, left:int, right:int, type:BORDER_*, value=0',
    'pyrDown pyrUp': 'size?:Size, border=BORDER_DEFAULT',
    'warpAffine warpPerspective': 'transform:Mat（仿射 2×3，透视 3×3）, size?:Size, flags=1, border=0, value=0',
    'add sub and or xor absdiff bitwiseAnd bitwiseOr bitwiseXor': _BINARY,
    'transform': 'matrix:Mat，列数为源通道数或通道数加一',
    'perspectiveTransform': 'matrix:Mat，二维点用 3×3，三维点用 4×4',
    'dct idct': 'flags=0，源为浮点矩阵',
    'dft idft': 'flags=0, nonzeroRows=0，源为浮点矩阵',
    'mul': 'scale:number 标量',
    'div': 'divisor:number 非零标量',
    'addWeighted': 'alpha:number, other:Mat, beta:number, gamma:number, type=-1',
    'reduce': 'dim:0 或 1, operation:REDUCE_*, dtype=-1',
    'mulSpectrums': 'other:Mat 频谱, dftRows=false, conjB=false',
    'normalize': 'alpha=1, beta=0, normType=NORM_L2, type=-1, ' + _MASK,
    'norm': 'other?:Mat, normType=NORM_L2, ' + _MASK,
    'drawCircle': 'center:Point2, radius:int, ' + _DRAW,
    'drawLine drawRectangle': 'start:Point2, end:Point2, ' + _DRAW,
    'drawArrowedLine': 'start:Point2, end:Point2, ' + _DRAW + ', tip=0.1',
    'putText': 'text:string, point:Point2, font:FONT_*, scale:number, color, thickness=1, lineType=8, bottom=false',
    'drawContours': 'contours:Contour[], color, idx=-1, level=2147483647, offset?:Point2, lineType=8, thickness=1, shift=0',
    'findContours': 'mode:RETR_*, method:CHAIN_APPROX_*, offset?:Point2',
    'moments': 'binary=false',
    'accumulate accumulateSquare': 'src:Mat, ' + _MASK,
    'accumulateProduct': 'a:Mat, b:Mat, ' + _MASK,
    'accumulateWeighted': 'src:Mat, alpha:number, ' + _MASK,
})
_MATRIX_OUT = _expand({
    'at': 'number 或 Vec（多通道）',
    'atRaw': 'number 或 number[]（多通道）',
    'set drawCircle drawLine drawArrowedLine drawRectangle putText drawContours': 'undefined，原地修改',
    'release': 'undefined，原矩阵不可再使用',
    'setTo accumulate accumulateSquare accumulateProduct accumulateWeighted': '原 Mat，原地更新',
    'copyTo': '目标 Mat，原地写入',
    'getData': 'bytes',
    'getDataAsArray': '按行排列的二维数组，多通道时每格是数值数组',
    'norm countNonZero': 'number',
    'minMaxLoc': '{minVal,maxVal,minLoc:Point2,maxLoc:Point2}',
    'mean': 'Vec4，依次为通道均值',
    'sum': 'number 或 Vec，按通道求和',
    'meanStdDev': '{mean:Mat,stddev:Mat}，两个矩阵都要释放',
    'split splitChannels': 'Mat[]，各通道分别释放',
    'findNonZero': 'Point2[]',
    'findContours': 'Contour[]',
    'moments': 'Moments',
})
_STATIC = set('addWeighted blur convertScaleAbs countNonZero findNonZero gaussianBlur mean meanStdDev medianBlur minMaxLoc mulSpectrums reduce split sum transform threshold cvtColor resize matchTemplate inRange canny eigen perspectiveTransform'.split())

# Constructor arguments in opencv-api.js are positional except where noted.
_CTOR = _expand({
    'Mat': 'rows:高, cols:宽, type:CV_*, fill=0。也可传 (数据数组,type)、通道 Mat 数组或空参',
    'Point Vec': '基类，无坐标。创建具体维度的 Point2、Vec3 等',
    'Size': 'width:number, height:number，省略两项时为 0×0',
    'TermCriteria': 'type:int, count:int, epsilon:number，空参时全为 0',
    'Rect': 'x:int, y:int, width:int, height:int，空参时全为 0',
    'RotatedRect': 'center?:Point2, size?:Size, angle=0（度）',
    'HistAxes': 'options:{channel:int,bins:int,ranges:[下界,上界]}',
    'KeyPoint': 'point:Point2, size:number, angle=-1, response=0, octave=0, classId=-1',
    'DescriptorMatch': 'query:int, train:int, distance:number',
    'BFMatcher': 'normType=NORM_L2, crossCheck=false，也可传同名选项对象',
    'SimpleBlobDetectorParams Moments MultiTracker DetectionROI FaceRecognizer': _NONE,
    'SimpleBlobDetector': 'params?:SimpleBlobDetectorParams',
    'BackgroundSubtractorKNN': 'history=500, dist2Threshold=400, detectShadows=true',
    'BackgroundSubtractorMOG2': 'history=500, varThreshold=16, detectShadows=true',
    'Contour': 'pts?:Point2[] 或 [x,y][]',
    'VideoCapture': _FILEREAD,
    'VideoWriter': 'path:string 新文件, code:fourcc 整数, fps:number, size:Size, isColor=true',
    'CascadeClassifier': 'xml:string，级联模型路径或 HAAR_*、LBP_* 的值',
    'ParamGrid': 'min,max,logStep 三个数，或仅传参数编号 0～5',
    'TrainData': 'samples:Mat, layout:ml.ROW_SAMPLE 或 COL_SAMPLE, responses:Mat, varIdx?, sampleIdx?, sampleWeights?, varType?',
    'SVM': '可选配置对象 {c,coef0,degree,gamma,nu,p,kernelType,classWeights:Mat,svmType}',
    'HOGDescriptor': '可选配置对象 {winSize,blockSize,blockStride,cellSize,nbins,derivAperture,winSigma,histogramNormType,L2HysThreshold,gammaCorrection,nlevels,signedGradient}',
    'TrackerMedianFlow': 'pointsInGrid?:2～32 的整数',
    'TrackerTLD': _NONE,
    'TrackerGOTURN': 'modelTxt="goturn.prototxt", modelBin="goturn.caffemodel"，也可传同名选项对象',
    'SuperpixelSLIC': 'image:Mat, algorithm=SLICO, regionSize=10, ruler=10',
    'SuperpixelLSC': 'image:Mat, regionSize=10, ratio=0.075',
    'SuperpixelSEEDS': 'image:Mat, num_superpixels:int, num_levels:int, prior=2, histogramBins=5, doubleStep=false',
    'EigenFaceRecognizer FisherFaceRecognizer': 'components=0, threshold?:number',
    'LBPHFaceRecognizer': 'radius=1, neighbors=8, gridX=8, gridY=8, threshold?:number',
    'OCRHMMClassifier OCRHMMDecoder': _OCR,
})
for _dims, _labels in [(2, 'x,y'), (3, 'x,y,z'), (4, 'w,x,y,z'), (6, 'u,v,w,x,y,z')]:
    for _prefix in (['Point', 'Vec'] if _dims <= 3 else ['Vec']):
        _CTOR[_prefix + str(_dims)] = _labels + '，可传等长数值数组'
for _tracker, _fields in _PARAMS.items():
    for _suffix in ('', 'Params'):
        _CTOR['Tracker' + _tracker + _suffix] = '可选配置对象 {' + _fields + '}'
for _name, _opts in {
    'ORB': 'maxFeatures=500, scaleFactor=1.2, nLevels=8, edgeThreshold=31, firstLevel=0, WTA_K=2, scoreType=0, patchSize=31, fastThreshold=20',
    'SIFT': 'nFeatures=0, nOctaveLayers=3, contrastThreshold=0.04, edgeThreshold=10, sigma=1.6',
    'FAST': 'threshold=10, nonmaxSuppression=true, type=2',
    'GFTT': 'maxFeatures=1000, qualityLevel=0.01, minDistance=1, blockSize=3, harrisDetector=false, k=0.04',
    'AGAST': 'threshold=10, nonmaxSuppression=true, type=3',
    'BRISK': 'thresh=30, octaves=3, patternScale=1',
    'SURF': 'hessianThreshold=100, nOctaves=4, nOctaveLayers=3, extended=false, upright=false',
    'AKAZE': 'descriptorType=5, descriptorSize=0, descriptorChannels=3, threshold=0.001, nOctaves=4, nOctaveLayers=4, diffusivity=1',
    'KAZE': 'extended=false, upright=false, threshold=0.001, nOctaves=4, nOctaveLayers=4, diffusivity=1',
    'MSER': 'delta=5, minArea=60, maxArea=14400, maxVariation=0.25, minDiversity=0.2, maxEvolution=200, areaThreshold=1.01, minMargin=0.003, edgeBlurSize=5',
}.items():
    _CTOR[_name + 'Detector'] = '可传对象或依次传 ' + _opts

_FUNCTIONS = _expand({
    'Rect.prototype.and Rect.prototype.or': ('other:Rect', 'Rect'),
    'Rect.prototype.rescale': ('scale:number', 'Rect'),
    'Rect.prototype.pad': ('比例:number 或边距:Size', 'Rect'),
    'Rect.prototype.toSquare RotatedRect.prototype.boundingRect': (_NONE, 'Rect'),
    'Moments.prototype.huMoments': (_NONE, 'number[7]'),
    'TrackerMIL.prototype.clear': (_NONE, _VOID),
    'TrackerMIL.prototype.init': ('frame:Mat, box:Rect', 'true，初始化失败抛出异常'),
    'TrackerMIL.prototype.update': ('frame:Mat', 'Rect'),
    'MSERDetector.prototype.detectRegions': ('image:Mat', '{msers:Point2[][],bboxes:Rect[]}'),
    'KeyPointDetector.prototype.detect': ('image:Mat', 'KeyPoint[]'),
    'FeatureDetector.prototype.compute': ('image:Mat, points:KeyPoint[]', _MAT),
    'Net.prototype.forward': ('names?:输出层名字符串或数组', 'Mat 或 Mat[]，各自释放'),
    'Net.prototype.setInput': ('blob:Mat, name=""', _VOID),
    'Net FeatureDetector KeyPointDetector': ('无可用的直接构造参数', '直接 new 会抛出 TypeError。使用模型加载函数或具体检测器'),
    'accumulate accumulateSquare': (_FEATURES + ', ' + _MASK, 'undefined，更新 dst'),
    'accumulateProduct': ('a:Mat, b:Mat, dst:Mat, ' + _MASK, 'undefined，更新 dst'),
    'accumulateWeighted': (_FEATURES + ', alpha:number, ' + _MASK, 'undefined，更新 dst'),
    'cartToPolar': ('x:Mat, y:Mat, degrees=false', '{magnitude:Mat,angle:Mat}，分别释放'),
    'polarToCart': ('magnitude:Mat, angle:Mat, degrees=false', '{x:Mat,y:Mat}，分别释放'),
    'getTextSize': ('text:string, font:FONT_*, scale:number, thickness=1', '{size:Size,baseLine:number}'),
    'applyColorMap': ('src:Mat, map:色表编号或 Mat', _MAT),
    'getRotationMatrix2D': ('center:Point2, angle:角度, scale=1', '2×3 ' + _MAT),
    'getStructuringElement': ('shape:MORPH_*, size:Size, anchor?:Point2', _MAT),
    'blobFromImage': ('image:Mat' + _BLOB, '四维 ' + _MAT),
    'blobFromImages': ('images:非空 Mat[]' + _BLOB, '四维 ' + _MAT),
    'getAffineTransform': (_PT + '，3 对点', '2×3 ' + _MAT),
    'getPerspectiveTransform': (_PT + '，4 对点', '3×3 ' + _MAT),
    'imread': (_FILEREAD + ', flags=IMREAD_COLOR', _MAT),
    'imdecode': ('bytes:字节序列, flags=IMREAD_COLOR', _MAT),
    'imencode': ('ext:扩展名如 ".png", image:Mat, flags?:编码参数整数数组', 'bytes'),
    'imwrite': ('path:带扩展名的输出路径, image:Mat, flags?:编码参数整数数组', _VOID),
    'getBuildInformation': (_NONE, 'string'),
    'getNumThreads getThreadNum': (_NONE, 'number'),
    'setNumThreads': ('n:int，修改进程的线程配置', _VOID),
    'fitLine': ('points:Point2[] 或 Point3[], distType:int, param:number, reps:number, aeps:number', 'number[]，依次为方向分量和线上点坐标'),
    'calcHist': ('image:Mat, axes:HistAxes[], ' + _MASK, _MAT),
    'solve': ('a:Mat, b:Mat, flags=0', _MAT),
    'goodFeaturesToTrack': ('image:Mat, maxCorners:int, quality:number, distance:number, mask?:Mat, block=3, gradient=3, harris=false, k=0.04', 'Point2[]'),
    'estimateAffine2D estimateAffinePartial2D': (_PT + _ALIGN, '{out:Mat,inliers:Mat}，分别释放'),
    'estimateAffine3D': ('a:三维点[], b:三维点[], error=3, confidence=0.99', '{returnValue:number,out:Mat,inliers:Mat}，分别释放'),
    'findHomography': (_PT + ', method=0, error=3, maxIters=2000, confidence=0.995', '{homography:Mat,mask:Mat}，分别释放'),
    'NMSBoxes': ('boxes:Rect[], scores:number[], scoreThreshold:number, nmsThreshold:number', 'number[] 保留的下标'),
    'readNet readNetFromTensorflow': (_FILEREAD, 'Net'),
    'readNetFromCaffe': ('txt:模型定义路径, bin?:权重路径', 'Caffe 网络对象，用完调用 release()'),
    'kmeans': ('data:二维或三维点数组, k:int, attempts=1, criteria?:TermCriteria, flags=KMEANS_PP_CENTERS', '{labels:number[],centers:Point2[] 或 Point3[]}'),
    'partition': ('data:数组, equivalent:(a,b) => boolean', '{labels:number[],numLabels:number}'),
    'inpaint': ('src:Mat, mask:Mat, radius:number, flags:INPAINT_*', _MAT),
    'fastNlMeansDenoisingColored': ('src:Mat, h=3, chroma=3, block=7, search=21', _MAT),
    'seamlessClone': ('src:Mat, dst:Mat, mask:Mat, center:Point2, flags:int', _MAT),
    'drawKeyPoints': ('image:Mat, points:KeyPoint[]', _MAT),
    'drawMatches': ('a:Mat, b:Mat, first:KeyPoint[], second:KeyPoint[], matches:DescriptorMatch[]', _MAT),
    'plot1DHist': ('hist:一维 Mat, image:Mat, color, line=8, thickness=1, shift=0', '原 image，已绘制'),
    'drawDetection': ('image:Mat, box:Rect, options?:{segmentFraction,color,thickness,lineType}', '原 Rect，图像原地修改'),
    'drawTextBox': ('image:Mat, origin:Point2, lines:含 text 的对象数组, alpha=0.6', '原 image，已绘制'),
    'composeRT': ('r1,t1,r2,t2 各为三维旋转向量或平移向量', 'rvec3 和 tvec3 为 Vec3，并返回 8 个需要释放的雅可比 Mat'),
    'projectPoints': ('objects:三维点[], r:旋转向量, t:平移向量, camera:Mat, dist?:畸变系数, aspect=0', '{imagePoints:Point2[],jacobian:Mat}，释放 jacobian'),
    'undistortPoints': ('points:二维点[], camera:Mat, dist?:畸变系数或 Mat', 'Point2[]'),
    'solveP3P': (_OBJ + ', flags=SOLVEPNP_P3P，3～4 对点', '{returnValue:boolean,rvecs:Mat[],tvecs:Mat[]}，各矩阵分别释放'),
    'solvePnP': (_OBJ + ', initial?:{rvec,tvec}, flags=SOLVEPNP_ITERATIVE', '{returnValue:boolean,rvec,tvec}，失败时两向量为 null'),
    'solvePnPRansac': (_OBJ + ', initial?:{rvec,tvec}, iters=100, error=8, confidence=0.99, flags=SOLVEPNP_ITERATIVE', '{returnValue:boolean,rvec,tvec,inliers:number[]}'),
    'findEssentialMat': (_PT + ', focal=1, pp=[0,0], method=RANSAC, prob=0.999, threshold=1', '{E:Mat,mask:Mat}，分别释放'),
    'findFundamentalMat': (_PT + ', method=FM_RANSAC, param1=3, param2=0.99', '{F:Mat,mask:Mat}，分别释放'),
    'recoverPose': ('E:Mat, ' + _PT + ', focal=1, pp=[0,0], ' + _MASK, '{returnValue:number,R:Mat,T:Vec3}，释放 R'),
    'computeCorrespondEpilines': ('points:二维点[], which:1 或 2, F:Mat', 'Vec3[]'),
    'sampsonDistance': ('a:二维点, b:二维点, F:Mat', 'number'),
    'getValidDisparityROI': ('a:Rect, b:Rect, minDisparity:int, count:正整数, windowSize:正整数', 'Rect'),
    'initCameraMatrix2D': (_STEREO + ', aspect=1', _MAT),
    'calibrateCamera': (_CALIBRATE, '{returnValue,rvecs,tvecs,distCoeffs}，写入 camera'),
    'calibrateCameraExtended': (_CALIBRATE, 'calibrateCamera 结果另含 perViewErrors、stdDeviationsIntrinsics 和 stdDeviationsExtrinsics，后两者为需释放的 Mat'),
    'stereoCalibrate': ('objects:三维点组, first,second:二维点组, camera1:Mat,d1,camera2:Mat,d2,size:Size,flags=CALIB_FIX_INTRINSIC,criteria?:TermCriteria', '{returnValue,R,T,E,F,distCoeffs1,distCoeffs2}，释放 R、E、F'),
    'stereoRectifyUncalibrated': (_PT + ', F:Mat, size:Size, threshold=5', '{returnValue:boolean,H1:Mat,H2:Mat}，分别释放'),
    'imshow imshowWait': ('name:string, image:Mat', _VOID),
    'moveWindow': ('name:string, x:int, y:int', _VOID),
    'destroyWindow': ('name:string', _VOID),
    'destroyAllWindows': (_NONE, _VOID),
    'waitKey waitKeyEx': ('delay=0 毫秒', 'number，未收到按键时为 -1'),
    'loadOCRHMMClassifierNM loadOCRHMMClassifierCNN': (_FILEREAD, 'OCRHMMClassifier，调用 release() 释放'),
    'createOCRHMMTransitionsTable': ('vocabulary:1～62 个不同的可打印 ASCII 字符, lexicon:非空词典字符串数组', _MAT),
    'isCustomMatAllocatorEnabled dangerousEnableCustomMatAllocator dangerousDisableCustomMatAllocator': (_NONE, 'boolean'),
    'getMemMetrics': (_NONE, '{TotalAlloc,TotalKnownByJS,NumAllocations,NumDeAllocations}'),
})


# External inputs and interactive actions are presented as explicit functions.
# Merely pasting these examples does not change a file or an engine setting.
_MANUAL = {
    'VideoCapture': ('path', 'new cv.VideoCapture(path)'),
    'VideoWriter': ('newPath', 'new cv.VideoWriter(newPath,cv.VideoWriter.fourcc("MJPG"),25,new cv.Size(320,240))'),
    'imread': ('path', 'cv.imread(path,cv.IMREAD_GRAYSCALE)'),
    'imwrite': ('newPath, image', 'cv.imwrite(newPath,image)'),
    'imshow': ('image', 'cv.imshow("preview",image)'),
    'imshowWait': ('image', 'cv.imshowWait("preview",image)'),
    'moveWindow': ('', 'cv.moveWindow("preview",40,80)'),
    'destroyWindow': ('', 'cv.destroyWindow("preview")'),
    'destroyAllWindows': ('', 'cv.destroyAllWindows()'),
    'waitKey': ('', 'cv.waitKey(10)'),
    'waitKeyEx': ('', 'cv.waitKeyEx(10)'),
    'setNumThreads': ('count', 'cv.setNumThreads(count)'),
    'dangerousEnableCustomMatAllocator': ('', 'cv.dangerousEnableCustomMatAllocator()'),
    'dangerousDisableCustomMatAllocator': ('', 'cv.dangerousDisableCustomMatAllocator()'),
    'loadOCRHMMClassifierCNN': ('path', 'cv.loadOCRHMMClassifierCNN(path)'),
    'loadOCRHMMClassifierNM': ('path', 'cv.loadOCRHMMClassifierNM(path)'),
    'OCRHMMClassifier': ('model, transitions, emissions', 'new cv.OCRHMMClassifier(model,"abc",transitions,emissions)'),
    'OCRHMMDecoder': ('model, transitions, emissions', 'new cv.OCRHMMDecoder(model,"abc",transitions,emissions)'),
    'readNet': ('path', 'cv.readNet(path)'),
    'readNetFromTensorflow': ('path', 'cv.readNetFromTensorflow(path)'),
    'readNetFromCaffe': ('txt, bin', 'cv.readNetFromCaffe(txt,bin)'),
    'Net.prototype.forward': ('net', 'net.forward()'),
    'Net.prototype.setInput': ('net, blob', 'net.setInput(blob)'),
}

_INFO = {
    'version': ('{major, minor}', '.major'),
    'xmodules': ('模块支持标志对象', '.dnn'),
    'termCriteria': ('终止条件常量对象', '.EPS'),
    'ml': ('统计学习常量对象', '.ROW_SAMPLE'),
    'statModel': ('统计模型标志对象', '.RAW_OUTPUT'),
}
_MAT_PREFIX = 'Mat.prototype.'


def _contract(key):
    if key.startswith(_MAT_PREFIX):
        method = key[len(_MAT_PREFIX):]
        if method in _MATRIX:
            return _MATRIX[method], _MATRIX_OUT.get(method, _MAT)
    if key in _STATIC:
        tail = _MATRIX[key]
        params = 'src:Mat' + (', ' + tail if tail != _NONE else '')
        return params, _MATRIX_OUT.get(key, _MAT)
    if key in _CTOR:
        return _CTOR[key], key + ' 实例'
    if re.fullmatch(r'(BFMatcher\.prototype\.(knnMatch|match)|match(Knn)?(BruteForce\w*|FlannBased))', key):
        knn = 'knn' in key.lower()
        return ('query:Mat, train:Mat' + (', k:正整数' if knn else ''), 'DescriptorMatch[]' + ('[]' if knn else ''))
    return _FUNCTIONS.get(key)


def _example(key, deferred):
    # Show natural values for simple reads, preserve assertions for multi-step
    # operations (including tests which deliberately expect a TypeError).
    if key in _MANUAL:
        args, expr = _MANUAL[key]
        if deferred:
            expr = expr.replace('(', 'Async(', 1)
        return 'function demo(' + args + ') {\n  var cv = opencv;\n  return ' + expr + ';\n}'
    name = 'opencv.' + key + ('Async' if deferred else '')
    fixture = _fixtures().get(name)
    if not fixture:
        return ''
    body = fixture.removeprefix('(function(cv){').removesuffix('})(opencv)')
    prefix = 'var cv = opencv;\n'
    if body.startswith('return ') and body.endswith(';'):
        return prefix + 'console.log(' + body[7:-1] + ');'
    # Most Mat examples use this exact arrangement. Keep cleanup even on failure.
    simple = re.fullmatch(r'var x=(.*?),y,r;try\{(.*?)r=(.*?);return (.*?)\}finally\{(.*?)\}', body)
    if simple:
        src, setup, call, check, cleanup = simple.groups()
        rows = ['var x = ' + src + ';']
        if setup:
            rows.append('var y;')
        rows.append('try {')
        if setup:
            rows.append('  ' + setup.replace('y=', 'y = ', 1))
        rows.extend(['  var r = ' + call + ';', '  console.log(' + check + ');', '} finally {'])
        if not setup:
            cleanup = cleanup.replace('if(y)y.release();', '')
        for line in cleanup.split(';'):
            if line:
                rows.append('  ' + line + ';')
        return prefix + '\n'.join(rows + ['}'])
    # Keep the Promise until the bridge has finished, then release the inputs.
    if deferred:
        return fixture + '.then(function(ok){ console.log(ok); });'
    return 'console.log(' + fixture + ');'


def describe(name: str, engine: str, access: str):
    """Return an exact public contract or None for unrecognized operations."""
    if name in ('opencv', '@autojs/opencv'):
        module = 'require("' + name + '")' if access == 'require' else name
        return dict(params='模块名字符串' if access == 'require' else '直接读取', returns='OpenCV 模块',
                    example='var cv = ' + module + ';\nconsole.log(cv.version.major);')
    if not name.startswith('opencv.'):
        return None
    key = name[7:]
    if key in _INFO:
        returns, field = _INFO[key]
        return dict(params='直接读取', returns=returns, example='console.log(' + name + field + ');')
    if key.startswith(('HAAR_', 'LBP_')):
        return dict(params='直接读取，按需准备模型文件', returns='string，XML 模型路径',
                    example='console.log(' + name + ');')
    if re.fullmatch(r'[A-Z][A-Za-z0-9]*_[\w]+', key) or key in ('FILLED','LMEDS','MSLIC','RANSAC','REGULAR','RHO','SLIC','SLICO'):
        return dict(params='直接读取', returns='number', example='console.log(' + name + ');')
    deferred = key.endswith('Async')
    key = key.removesuffix('Async')
    result = _contract(key)
    if not result:
        return None
    params, returns = result
    if returns == 'bytes':
        returns = 'Buffer' if engine == 'nodejs' else ('Buffer 或 Uint8Array，取决于引擎' if engine == 'all' else 'Uint8Array')
    if deferred:
        returns = 'Promise，成功时得到 ' + returns
    return dict(params=params, returns=returns, example=_example(key, deferred))

