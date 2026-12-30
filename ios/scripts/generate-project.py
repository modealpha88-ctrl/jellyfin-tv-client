"""Generate a dependency-free Xcode project with a real iOS application target."""
import base64,json,pathlib,hashlib
root=pathlib.Path(__file__).resolve().parents[1]
assets=root/'App/Assets.xcassets'
for folder in [assets,assets/'AppIcon.appiconset',assets/'Brand.imageset']:folder.mkdir(parents=True,exist_ok=True)
(assets/'Contents.json').write_text(json.dumps({"info":{"author":"xcode","version":1}}))
icon=base64.b64decode((root/'App/brand.png.b64').read_text())
for folder,name,images in [
 (assets/'AppIcon.appiconset','AppIcon.png',[{"filename":"AppIcon.png","idiom":"universal","platform":"ios","size":"1024x1024"}]),
 (assets/'Brand.imageset','Brand.png',[{"filename":"Brand.png","idiom":"universal"}])
]:
 (folder/name).write_bytes(icon)
 (folder/'Contents.json').write_text(json.dumps({"images":images,"info":{"author":"xcode","version":1}}))
def ident(name):return hashlib.sha256(name.encode()).hexdigest()[:24].upper()
def q(s):return json.dumps(s)
objs={}
def add(name,body):
 k=ident(name);objs[k]=body;return k
def arr(vals):return '('+','.join(vals)+',)' if vals else '()'
files=sorted([str(x.relative_to(root)) for x in (root/'App').glob('*.swift')])+['Sources/SilvrCore/Core.swift']
refs=[];build=[]
for name in files:
 ref=add('ref:'+name,'{isa = PBXFileReference; lastKnownFileType = sourcecode.swift; path = '+q(name)+'; sourceTree = "<group>"; }')
 refs.append(ref);build.append(add('build:'+name,'{isa = PBXBuildFile; fileRef = '+ref+'; }'))
assetref=add('assets','{isa = PBXFileReference; lastKnownFileType = folder.assetcatalog; path = "App/Assets.xcassets"; sourceTree = "<group>"; }');refs.append(assetref)
assetbuild=add('assetsbuild','{isa = PBXBuildFile; fileRef = '+assetref+'; }')
product=add('product','{isa = PBXFileReference; explicitFileType = wrapper.application; path = Silvrflix.app; sourceTree = BUILT_PRODUCTS_DIR; }')
products=add('products','{isa = PBXGroup; children = '+arr([product])+'; name = Products; sourceTree = "<group>"; }')
group=add('group','{isa = PBXGroup; children = '+arr(refs+[products])+'; sourceTree = "<group>"; }')
sourcephase=add('sources','{isa = PBXSourcesBuildPhase; buildActionMask = 2147483647; files = '+arr(build)+'; runOnlyForDeploymentPostprocessing = 0; }')
resources=add('resources','{isa = PBXResourcesBuildPhase; buildActionMask = 2147483647; files = '+arr([assetbuild])+'; runOnlyForDeploymentPostprocessing = 0; }')
frameworks=add('frameworks','{isa = PBXFrameworksBuildPhase; buildActionMask = 2147483647; files = (); runOnlyForDeploymentPostprocessing = 0; }')
def configs(key,settings):
 ids=[]
 for name in ('Debug','Release'):
  fields=' '.join(k+' = '+q(str(v))+';' for k,v in settings.items())
  ids.append(add(key+name,'{isa = XCBuildConfiguration; buildSettings = {'+fields+'}; name = '+name+'; }'))
 return add(key+'list','{isa = XCConfigurationList; buildConfigurations = '+arr(ids)+'; defaultConfigurationIsVisible = 0; defaultConfigurationName = Release; }')
projconf=configs('project',{'SDKROOT':'iphoneos','IPHONEOS_DEPLOYMENT_TARGET':'16.0','SWIFT_VERSION':'5.0','CLANG_ENABLE_MODULES':'YES','SWIFT_OPTIMIZATION_LEVEL':'-O'})
targetconf=configs('target',{'PRODUCT_NAME':'Silvrflix','PRODUCT_BUNDLE_IDENTIFIER':'com.modealpha88.silvrflix.ios','TARGETED_DEVICE_FAMILY':'1,2','GENERATE_INFOPLIST_FILE':'YES','INFOPLIST_KEY_CFBundleDisplayName':'Silvrflix','INFOPLIST_KEY_UILaunchScreen_Generation':'YES','INFOPLIST_KEY_UISupportedInterfaceOrientations':'UIInterfaceOrientationPortrait UIInterfaceOrientationLandscapeLeft UIInterfaceOrientationLandscapeRight','INFOPLIST_KEY_UISupportedInterfaceOrientations_iPad':'UIInterfaceOrientationPortrait UIInterfaceOrientationPortraitUpsideDown UIInterfaceOrientationLandscapeLeft UIInterfaceOrientationLandscapeRight','MARKETING_VERSION':'1.0.0','CURRENT_PROJECT_VERSION':'1','ASSETCATALOG_COMPILER_APPICON_NAME':'AppIcon','CODE_SIGN_STYLE':'Automatic','ENABLE_USER_SCRIPT_SANDBOXING':'YES','LD_RUNPATH_SEARCH_PATHS':'$(inherited) @executable_path/Frameworks'})
target=add('target','{isa = PBXNativeTarget; name = Silvrflix; productName = Silvrflix; productReference = '+product+'; productType = "com.apple.product-type.application"; buildConfigurationList = '+targetconf+'; buildPhases = '+arr([sourcephase,frameworks,resources])+'; buildRules = (); dependencies = (); }')
project=add('project','{isa = PBXProject; attributes = { LastSwiftUpdateCheck = 1600; LastUpgradeCheck = 1600; }; buildConfigurationList = '+projconf+'; compatibilityVersion = "Xcode 14.0"; developmentRegion = en; hasScannedForEncodings = 0; knownRegions = (en,Base); mainGroup = '+group+'; productRefGroup = '+products+'; projectDirPath = ""; projectRoot = ""; targets = '+arr([target])+'; }')
dest=root/'Silvrflix.xcodeproj';dest.mkdir(exist_ok=True)
(dest/'project.pbxproj').write_text('// !$*UTF8*$!\n{ archiveVersion = 1; classes = {}; objectVersion = 56; objects = {\n'+'\n'.join(k+' = '+v+';' for k,v in objs.items())+'\n}; rootObject = '+project+'; }\n')
